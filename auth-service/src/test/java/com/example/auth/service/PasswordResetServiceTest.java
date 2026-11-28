package com.example.auth.service;

import com.example.auth.dto.auth.ForgotPasswordRequest;
import com.example.auth.dto.auth.ResetPasswordRequest;
import com.example.auth.entity.AuthPasswordReset;
import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.repository.AuthPasswordResetRepository;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PasswordResetServiceTest {

    @Mock
    private AuthUserRepository userRepository;

    @Mock
    private AuthPasswordResetRepository resetRepository;

    @Mock
    private AuthRefreshTokenRepository refreshTokenRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private MailService mailService;

    @InjectMocks
    private PasswordResetService passwordResetService;

    private AuthUser testUser;
    private UUID userId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        testUser = new AuthUser();
        testUser.setId(userId);
        testUser.setEmail("user@snapgram.com");
        testUser.setUsername("snapuser");
        testUser.setPasswordHash("hashed_old_password");
    }

    @Test
    @DisplayName("requestReset when user exists should save reset record and send email via MailService")
    void requestReset_WhenUserExists_ShouldSaveRecordAndSendMail() {
        ForgotPasswordRequest request = new ForgotPasswordRequest();
        request.setEmail("user@snapgram.com");

        when(userRepository.findByEmail("user@snapgram.com")).thenReturn(Optional.of(testUser));

        passwordResetService.requestReset(request, "127.0.0.1");

        verify(resetRepository).invalidateActiveTokens(eq(userId), any(Instant.class));
        verify(resetRepository).save(any(AuthPasswordReset.class));

        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(mailService).sendPasswordResetEmail(eq("user@snapgram.com"), tokenCaptor.capture());

        assertThat(tokenCaptor.getValue()).isNotBlank();
    }

    @Test
    @DisplayName("requestReset when user does not exist should do nothing (anti-enumeration)")
    void requestReset_WhenUserDoesNotExist_ShouldDoNothing() {
        ForgotPasswordRequest request = new ForgotPasswordRequest();
        request.setEmail("unknown@snapgram.com");

        when(userRepository.findByEmail("unknown@snapgram.com")).thenReturn(Optional.empty());

        passwordResetService.requestReset(request, "127.0.0.1");

        verify(resetRepository, never()).invalidateActiveTokens(any(), any());
        verify(resetRepository, never()).save(any());
        verify(mailService, never()).sendPasswordResetEmail(any(), any());
    }

    @Test
    @DisplayName("resetPassword when token is valid should update password hash and revoke refresh tokens")
    void resetPassword_WhenValidToken_ShouldSucceed() {
        String rawToken = "sample-valid-token";
        String tokenHash = PasswordResetService.sha256(rawToken);

        AuthPasswordReset reset = new AuthPasswordReset();
        reset.setId(UUID.randomUUID());
        reset.setUserId(userId);
        reset.setTokenHash(tokenHash);
        reset.setExpiresAt(Instant.now().plusSeconds(600));

        ResetPasswordRequest request = new ResetPasswordRequest();
        request.setToken(rawToken);
        request.setNewPassword("NewSecurePassword123!");

        when(resetRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(reset));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("NewSecurePassword123!", "hashed_old_password")).thenReturn(false);
        when(passwordEncoder.encode("NewSecurePassword123!")).thenReturn("hashed_new_password");
        when(refreshTokenRepository.findActiveByUserId(userId)).thenReturn(java.util.Collections.emptyList());

        passwordResetService.resetPassword(request);

        assertThat(reset.getUsedAt()).isNotNull();
        assertThat(testUser.getPasswordHash()).isEqualTo("hashed_new_password");
        verify(refreshTokenRepository).findActiveByUserId(userId);
    }

    @Test
    @DisplayName("resetPassword when new password equals current password should throw exception")
    void resetPassword_WhenNewPasswordEqualsCurrent_ShouldThrowException() {
        String rawToken = "sample-valid-token";
        String tokenHash = PasswordResetService.sha256(rawToken);

        AuthPasswordReset reset = new AuthPasswordReset();
        reset.setId(UUID.randomUUID());
        reset.setUserId(userId);
        reset.setTokenHash(tokenHash);
        reset.setExpiresAt(Instant.now().plusSeconds(600));

        ResetPasswordRequest request = new ResetPasswordRequest();
        request.setToken(rawToken);
        request.setNewPassword("SamePassword123!");

        when(resetRepository.findByTokenHash(tokenHash)).thenReturn(Optional.of(reset));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("SamePassword123!", "hashed_old_password")).thenReturn(true);

        assertThatThrownBy(() -> passwordResetService.resetPassword(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must differ from the current password");

        verify(refreshTokenRepository, never()).findActiveByUserId(any());
    }

    @Test
    void normalizesEmailAndStoresOnlyTokenDigestWithAuditMetadata() {
        var request = new ForgotPasswordRequest();
        request.setEmail("USER@SNAPGRAM.COM");
        when(userRepository.findByEmail("user@snapgram.com")).thenReturn(Optional.of(testUser));
        Instant before = Instant.now();

        passwordResetService.requestReset(request, "192.0.2.19");

        Instant after = Instant.now();
        var reset = ArgumentCaptor.forClass(AuthPasswordReset.class);
        var rawToken = ArgumentCaptor.forClass(String.class);
        var order = inOrder(resetRepository, mailService);
        order.verify(resetRepository).invalidateActiveTokens(eq(userId), any(Instant.class));
        order.verify(resetRepository).save(reset.capture());
        order.verify(mailService).sendPasswordResetEmail(eq("user@snapgram.com"), rawToken.capture());
        assertThat(java.util.Base64.getUrlDecoder().decode(rawToken.getValue())).hasSize(32);
        assertThat(reset.getValue().getTokenHash()).isEqualTo(PasswordResetService.sha256(rawToken.getValue()))
                .isNotEqualTo(rawToken.getValue());
        assertThat(reset.getValue().getUserId()).isEqualTo(userId);
        assertThat(reset.getValue().getIpAddress()).isEqualTo("192.0.2.19");
        assertThat(reset.getValue().getExpiresAt()).isBetween(before.plusSeconds(900), after.plusSeconds(900));
    }

    @Test
    void unknownTokenDoesNotLoadUserOrChangeCredentials() {
        assertResetRejected("Invalid or expired reset token");

        verifyNoInteractions(userRepository);
    }

    @Test
    void usedTokenDoesNotLoadUserOrChangeCredentials() {
        givenResetRecord().setUsedAt(Instant.now());

        assertResetRejected("Reset token has already been used");

        verifyNoInteractions(userRepository);
    }

    @Test
    void expiredTokenDoesNotLoadUserOrChangeCredentials() {
        givenResetRecord().setExpiresAt(Instant.now().minusSeconds(60));

        assertResetRejected("Reset token has expired");

        verifyNoInteractions(userRepository);
    }

    @Test
    void validTokenForMissingUserIsNotConsumed() {
        AuthPasswordReset reset = givenResetRecord();

        assertResetRejected("User not found");

        assertThat(reset.getUsedAt()).isNull();
        verify(userRepository).findById(userId);
    }

    @Test
    void validResetRevokesEveryActiveSessionAfterSavingCredentialsAndConsumingToken() {
        AuthPasswordReset reset = givenResetRecord();
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(passwordEncoder.encode("new-secure-password")).thenReturn("new-hash");
        var first = new AuthRefreshToken();
        var second = new AuthRefreshToken();
        when(refreshTokenRepository.findActiveByUserId(userId)).thenReturn(List.of(first, second));
        Instant before = Instant.now();

        passwordResetService.resetPassword(resetRequest());

        Instant after = Instant.now();
        assertThat(testUser.getPasswordHash()).isEqualTo("new-hash");
        assertThat(reset.getUsedAt()).isBetween(before, after);
        assertThat(first.getRevokedAt()).isBetween(reset.getUsedAt(), after);
        assertThat(second.getRevokedAt()).isEqualTo(first.getRevokedAt());
        var order = inOrder(userRepository, resetRepository, refreshTokenRepository);
        order.verify(userRepository).save(testUser);
        order.verify(resetRepository).save(reset);
        order.verify(refreshTokenRepository).findActiveByUserId(userId);
        order.verify(refreshTokenRepository).save(same(first));
        order.verify(refreshTokenRepository).save(same(second));
    }

    @Test
    void cleanupPassesCurrentCutoffToResetRepository() {
        Instant before = Instant.now();

        passwordResetService.deleteExpiredTokens();

        Instant after = Instant.now();
        var cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(resetRepository).deleteExpired(cutoff.capture());
        assertThat(cutoff.getValue()).isBetween(before, after);
    }

    private void assertResetRejected(String reason) {
        assertThatThrownBy(() -> passwordResetService.resetPassword(resetRequest()))
                .isInstanceOf(InvalidCredentialsException.class).hasMessage(reason);
        verify(resetRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder, refreshTokenRepository);
    }

    private AuthPasswordReset givenResetRecord() {
        var reset = new AuthPasswordReset();
        reset.setUserId(userId);
        reset.setExpiresAt(Instant.now().plusSeconds(600));
        when(resetRepository.findByTokenHash(PasswordResetService.sha256(resetRequest().getToken())))
                .thenReturn(Optional.of(reset));
        return reset;
    }

    private static ResetPasswordRequest resetRequest() {
        var request = new ResetPasswordRequest();
        request.setToken("issued-token");
        request.setNewPassword("new-secure-password");
        return request;
    }
}
