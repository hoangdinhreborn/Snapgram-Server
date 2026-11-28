package com.example.auth.service.user;

import com.example.auth.dto.auth.ChangePasswordRequest;
import com.example.auth.dto.user.ActivityStatusRequest;
import com.example.auth.dto.user.PrivacySettingRequest;
import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.entity.AuthUser;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceAccountTest {
    private static final UUID ID = UUID.fromString("44147809-8551-40f1-bf09-a8eeaf6043a2");
    private static final String CURRENT = "old-password";
    private static final String NEXT = "new-password";
    private static final String OLD_HASH = "old-hash";

    @Mock private AuthUserRepository users;
    @Mock private AuthRefreshTokenRepository tokens;
    @Mock private PasswordEncoder encoder;
    @Mock private KafkaTemplate<String, Object> kafka;
    @InjectMocks private UserService service;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = new AuthUser();
        user.setId(ID);
        user.setPasswordHash(OLD_HASH);
        when(users.findById(ID)).thenReturn(Optional.of(user));
    }

    @Test
    void changingPasswordPersistsNewHashAndRevokesEveryActiveToken() {
        when(encoder.matches(CURRENT, OLD_HASH)).thenReturn(true);
        when(encoder.encode(NEXT)).thenReturn("new-hash");
        var first = new AuthRefreshToken();
        var second = new AuthRefreshToken();
        when(tokens.findActiveByUserId(ID)).thenReturn(List.of(first, second));
        Instant before = Instant.now();

        service.changePassword(ID, passwordRequest());

        assertThat(user.getPasswordHash()).isEqualTo("new-hash");
        assertThat(first.getRevokedAt()).isBetween(before, Instant.now());
        assertThat(second.getRevokedAt()).isEqualTo(first.getRevokedAt());
        var order = inOrder(users, tokens);
        order.verify(users).save(user);
        order.verify(tokens).findActiveByUserId(ID);
        order.verify(tokens).save(same(first));
        order.verify(tokens).save(same(second));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsIncorrectCurrentPasswordOrReusedPassword(boolean shouldUseReuseCheck) {
        if (shouldUseReuseCheck) {
            when(encoder.matches(CURRENT, OLD_HASH)).thenReturn(true);
            when(encoder.matches(NEXT, OLD_HASH)).thenReturn(true);
        }

        assertThatThrownBy(() -> service.changePassword(ID, passwordRequest()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(shouldUseReuseCheck ? "New password must differ from the current password"
                        : "Current password is incorrect");

        assertThat(user.getPasswordHash()).isEqualTo(OLD_HASH);
        verify(users, never()).save(any());
        verify(encoder, never()).encode(anyString());
        verifyNoInteractions(tokens);
    }

    @Test
    void updatesActivityVisibilityAndOmitsLastSeenWhenDisabled() {
        Instant lastSeen = Instant.parse("2024-05-18T10:15:30Z");
        user.setLastSeenAt(lastSeen);
        var request = new ActivityStatusRequest();
        request.setShowActivityStatus(false);

        var profile = service.updateActivityStatus(ID, request);

        assertThat(profile.isShowActivityStatus()).isFalse();
        assertThat(profile.getLastSeenAt()).isNull();
        assertThat(user.getLastSeenAt()).isEqualTo(lastSeen);
        verify(users).save(user);
    }

    @Test
    void heartbeatPersistsARecentTimestamp() {
        Instant before = Instant.now();

        service.heartbeat(ID);

        assertThat(user.getLastSeenAt()).isBetween(before, Instant.now());
        verify(users).save(user);
    }

    @Test
    void privacyUpdateStillPersistsAndReturnsProfileWhenKafkaThrows() {
        when(kafka.send(eq("user.events"), eq(ID.toString()), anyMap()))
                .thenThrow(new IllegalStateException("Kafka unavailable"));
        var request = new PrivacySettingRequest();
        request.setPrivateAccount(true);

        var result = service.updatePrivacy(ID, request);

        assertThat(result.isPrivateAccount()).isTrue();
        assertThat(user.isPrivateAccount()).isTrue();
        verify(users).save(user);
        verify(kafka).send(eq("user.events"), eq(ID.toString()), argThat(event ->
                event instanceof Map<?, ?> payload && payload.get("eventType").equals("PRIVACY_CHANGED")));
    }

    private static ChangePasswordRequest passwordRequest() {
        var request = new ChangePasswordRequest();
        request.setCurrentPassword(CURRENT);
        request.setNewPassword(NEXT);
        return request;
    }
}
