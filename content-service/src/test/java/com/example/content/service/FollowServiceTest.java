package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.entity.*;
import com.example.content.exception.*;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.UserPrivacyViewRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FollowServiceTest {
    @Mock FollowRepository followRepository;
    @Mock UserPrivacyViewRepository userPrivacyViewRepository;
    @Mock KafkaTemplate<String, Object> kafkaTemplate;
    @Mock AuthServiceClient authServiceClient;
    @InjectMocks FollowService service;

    private final UUID follower = UUID.randomUUID();
    private final UUID target = UUID.randomUUID();
    private final UUID followId = UUID.randomUUID();

    @Test
    void selfFollowFailsWithoutReadingOrWritingAnything() {
        assertThatThrownBy(() -> service.follow(follower, follower))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("You cannot follow yourself");
        verifyNoInteractions(followRepository, userPrivacyViewRepository, authServiceClient, kafkaTemplate);
    }

    @Test
    void existingRequestIsRejectedBeforePrivacyLookup() {
        when(followRepository.findByFollowerIdAndFollowingId(follower, target))
                .thenReturn(Optional.of(relationship(FollowStatus.PENDING)));

        assertThatThrownBy(() -> service.follow(follower, target)).isInstanceOf(DuplicateResourceException.class);
        verify(followRepository, never()).save(any());
        verifyNoInteractions(userPrivacyViewRepository, authServiceClient, kafkaTemplate);
    }

    @Test
    void localPrivateAccountCreatesPendingRequestWithoutPublishing() {
        var privacy = new UserPrivacyView();
        privacy.setPrivate(true);
        when(userPrivacyViewRepository.findById(target)).thenReturn(Optional.of(privacy));
        assignFollowId();

        var response = service.follow(follower, target);

        assertThat(response.getStatus()).isEqualTo("PENDING");
        assertThat(response.getFollowerId()).isEqualTo(follower.toString());
        assertThat(response.getFollowingId()).isEqualTo(target.toString());
        verifyNoInteractions(authServiceClient, kafkaTemplate);
    }

    @Test
    void missingLocalPrivacyFallsBackToAuthProfile() {
        var summary = mock(AuthServiceClient.UserSummary.class);
        when(summary.isPrivateAccount()).thenReturn(true);
        when(authServiceClient.getUserSummary(target)).thenReturn(summary);
        assignFollowId();

        assertThat(service.follow(follower, target).getStatus()).isEqualTo("PENDING");
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void someoneElseCannotAcceptOrRejectRequest() {
        when(followRepository.findById(followId)).thenReturn(Optional.of(relationship(FollowStatus.PENDING)));

        assertThatThrownBy(() -> service.acceptRequest(followId, follower)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.rejectRequest(followId, follower)).isInstanceOf(AccessDeniedException.class);
        verify(followRepository, never()).save(any());
        verify(followRepository, never()).delete(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void ownerCannotAcceptAnAlreadyAcceptedRequest() {
        when(followRepository.findById(followId)).thenReturn(Optional.of(relationship(FollowStatus.ACCEPTED)));

        assertThatThrownBy(() -> service.acceptRequest(followId, target))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Request is not pending");
        verify(followRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void lookupDistinguishesSelfMissingAndPendingRelationships() {
        assertThat(service.getFollowStatus(follower, follower).getStatus()).isEqualTo("SELF");
        verifyNoInteractions(followRepository);
        when(followRepository.findByFollowerIdAndFollowingId(follower, target))
                .thenReturn(Optional.empty(), Optional.of(relationship(FollowStatus.PENDING)));

        var missing = service.getFollowStatus(follower, target);
        var pending = service.getFollowStatus(follower, target);

        assertThat(missing.isFollowing()).isFalse();
        assertThat(missing.getStatus()).isNull();
        assertThat(pending.isFollowing()).isTrue();
        assertThat(pending.getStatus()).isEqualTo("PENDING");
    }

    @Test
    void pendingRequestsUseRecipientStatusAndRequestedPage() {
        var pageable = PageRequest.of(0, 2);
        when(followRepository.findByFollowingIdAndStatusOrderByCreatedAtDesc(target, FollowStatus.PENDING, pageable))
                .thenReturn(new PageImpl<>(List.of(relationship(FollowStatus.PENDING)), pageable, 3));

        var page = service.getPendingRequests(target, pageable);

        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getContent()).singleElement()
                .satisfies(request -> assertThat(request.getStatus()).isEqualTo("PENDING"));
    }

    private void assignFollowId() {
        when(followRepository.save(any())).thenAnswer(invocation -> {
            Follow follow = invocation.getArgument(0);
            follow.setId(followId);
            return follow;
        });
    }

    private Follow relationship(FollowStatus status) {
        var follow = new Follow();
        follow.setId(followId);
        follow.setFollowerId(follower);
        follow.setFollowingId(target);
        follow.setStatus(status);
        return follow;
    }

    @Test
    void missingRelationCannotBeUnfollowed() {
        assertThatThrownBy(() -> service.unfollow(follower, target))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Follow relationship not found");

        verify(followRepository, never()).delete(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void failedFollowWriteDoesNotPublishAcceptance() {
        var error = new IllegalStateException("database unavailable");
        when(authServiceClient.getUserSummary(target))
                .thenReturn(AuthServiceClient.UserSummary.builder().privateAccount(false).build());
        when(followRepository.save(argThat(follow -> follow.getStatus() == FollowStatus.ACCEPTED
                && target.equals(follow.getFollowingId())))).thenThrow(error);

        assertThatThrownBy(() -> service.follow(follower, target)).isSameAs(error);
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void followingPageMapsOnlyAcceptedRelationshipsReturnedForFollower() {
        var pageable = PageRequest.of(1, 2);
        when(followRepository.findByFollowerIdAndStatus(follower, FollowStatus.ACCEPTED, pageable))
                .thenReturn(new PageImpl<>(List.of(relationship(FollowStatus.ACCEPTED)), pageable, 3));

        var result = service.getFollowing(follower, pageable);

        assertThat(result.getTotalElements()).isEqualTo(3);
        assertThat(result.isLast()).isTrue();
        assertThat(result.getContent()).singleElement().satisfies(follow -> {
            assertThat(follow.getFollowingId()).isEqualTo(target.toString());
            assertThat(follow.getStatus()).isEqualTo("ACCEPTED");
        });
    }
}
