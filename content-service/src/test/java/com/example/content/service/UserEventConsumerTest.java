package com.example.content.service;

import org.junit.jupiter.params.ParameterizedTest;
import com.example.content.client.AuthServiceClient;
import com.example.content.entity.UserPrivacyView;
import com.example.content.repository.UserPrivacyViewRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserEventConsumerTest {

    @Mock
    private UserPrivacyViewRepository userPrivacyViewRepository;

    @Mock
    private FollowService followService;

    @Mock
    private AuthServiceClient authServiceClient;

    @Mock
    private ObjectProvider<CacheManager> cacheManagerProvider;

    @InjectMocks
    private UserEventConsumer userEventConsumer;

    @Test
    void handleUserEvent_UserBlocked_CallsRemoveMutualFollow() {
        UUID blockerId = UUID.randomUUID();
        UUID blockedId = UUID.randomUUID();

        Map<String, Object> payload = Map.of(
                "eventType", "USER_BLOCKED",
                "blockerId", blockerId.toString(),
                "blockedId", blockedId.toString()
        );

        userEventConsumer.handleUserEvent(payload);

        verify(followService).removeMutualFollow(blockerId, blockedId);
        verify(authServiceClient).evictBlockCache(blockerId, blockedId);
        verifyNoInteractions(userPrivacyViewRepository);
    }

    @Test
    void handleUserEvent_PrivacyChanged_UpdatesPrivacy() {
        UUID userId = UUID.randomUUID();

        Map<String, Object> payload = Map.of(
                "eventType", "PRIVACY_CHANGED",
                "userId", userId.toString(),
                "isPrivate", true
        );

        when(userPrivacyViewRepository.findById(userId)).thenReturn(Optional.empty());

        userEventConsumer.handleUserEvent(payload);

        ArgumentCaptor<UserPrivacyView> captor = ArgumentCaptor.forClass(UserPrivacyView.class);
        verify(userPrivacyViewRepository).save(captor.capture());
        assertThat(captor.getValue().getUserId()).isEqualTo(userId);
        assertThat(captor.getValue().isPrivate()).isTrue();
        verifyNoInteractions(followService);
    }

    @Test
    void unblockEvictsBlockAndPostCachesWithoutRestoringFollows() {
        var blockerId = UUID.randomUUID();
        var blockedId = UUID.randomUUID();
        var postCache = stubPostCache();

        userEventConsumer.handleUserEvent(Map.of("eventType", "USER_UNBLOCKED",
                "blockerId", blockerId.toString(), "blockedId", blockedId.toString()));

        verify(authServiceClient).evictBlockCache(blockerId, blockedId);
        verify(postCache).clear();
        verifyNoInteractions(followService, userPrivacyViewRepository);
    }

    @Test
    void verificationChangeEvictsProfileAndPostCaches() {
        var userId = UUID.randomUUID();
        var postCache = stubPostCache();

        userEventConsumer.handleUserEvent(Map.of("eventType", "BLUE_TICK_CHANGED", "userId", userId.toString()));

        verify(authServiceClient).evict(userId);
        verify(postCache).clear();
        verifyNoInteractions(followService, userPrivacyViewRepository);
    }

    @Test
    void malformedOrIncompletePayloadDoesNotTouchDependencies() {
        userEventConsumer.handleUserEvent(Map.of("eventType", "PRIVACY_CHANGED", "userId", "broken", "isPrivate", true));
        userEventConsumer.handleUserEvent(Map.of("eventType", "USER_BLOCKED", "blockerId", UUID.randomUUID().toString()));
        userEventConsumer.handleUserEvent(Map.of());

        verifyNoInteractions(userPrivacyViewRepository, followService, authServiceClient, cacheManagerProvider);
    }

    private Cache stubPostCache() {
        var cache = mock(Cache.class);
        var manager = mock(CacheManager.class);
        when(cacheManagerProvider.getIfAvailable()).thenReturn(manager);
        when(manager.getCache("posts")).thenReturn(cache);
        return cache;
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown", "PRIVACY_CHANGED", "BLUE_TICK_CHANGED", "USER_UNBLOCKED"})
    void unknownOrIncompleteEventDoesNotChangeState(String eventType) {
        userEventConsumer.handleUserEvent(Map.of("eventType", eventType));

        verifyNoInteractions(userPrivacyViewRepository, followService, authServiceClient, cacheManagerProvider);
    }

    @Test
    void nullPrivacyFlagDoesNotClearAnExistingSetting() {
        var payload = new HashMap<String, Object>();
        payload.put("eventType", "PRIVACY_CHANGED");
        payload.put("userId", UUID.randomUUID().toString());
        payload.put("isPrivate", null);

        userEventConsumer.handleUserEvent(payload);

        verifyNoInteractions(userPrivacyViewRepository, followService, authServiceClient);
    }

    @Test
    void privacyWriteFailureDoesNotTriggerUnrelatedChanges() {
        var userId = UUID.randomUUID();
        var view = new UserPrivacyView();
        view.setUserId(userId);
        when(userPrivacyViewRepository.findById(userId)).thenReturn(Optional.of(view));
        when(userPrivacyViewRepository.save(view)).thenThrow(new IllegalStateException("database unavailable"));

        assertThatCode(() -> userEventConsumer.handleUserEvent(Map.of(
                "eventType", "PRIVACY_CHANGED", "userId", userId.toString(), "isPrivate", true)))
                .doesNotThrowAnyException();

        assertThat(view.isPrivate()).isTrue();
        verify(userPrivacyViewRepository).save(view);
        verifyNoInteractions(followService, authServiceClient, cacheManagerProvider);
    }
}
