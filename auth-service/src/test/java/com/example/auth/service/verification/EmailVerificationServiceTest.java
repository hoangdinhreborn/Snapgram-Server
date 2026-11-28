package com.example.auth.service.verification;

import com.example.auth.dto.auth.ChangeEmailRequest;
import com.example.auth.entity.AuthEmailVerification;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.DuplicateUserException;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.repository.AuthEmailVerificationRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.service.EmailVerificationService;
import com.example.auth.service.MailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class EmailVerificationServiceTest {
    private static final UUID USER_ID = UUID.fromString("b22436d9-0e31-49d6-9ea8-542859e7f28b");
    private static final String EMAIL = "maya@example.com";
    private static final String NEW_EMAIL = "maya.new@example.com";
    private static final String RAW_TOKEN = "verification-token";
    private static final String PASSWORD = "current-password";
    private static final String PASSWORD_HASH = "password-hash";

    @Mock private AuthUserRepository users;
    @Mock private AuthEmailVerificationRepository tokens;
    @Mock private PasswordEncoder encoder;
    @Mock private MailService mail;
    @InjectMocks private EmailVerificationService service;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = new AuthUser();
        user.setId(USER_ID);
        user.setEmail(EMAIL);
        user.setPasswordHash(PASSWORD_HASH);
    }

    @Test
    void sendsCurrentAddressATokenAndStoresOnlyItsDigest() {
        givenUser();
        Instant before = Instant.now();

        service.sendVerificationEmail(USER_ID);

        assertIssuedToken(EMAIL, null, before, Instant.now());
        assertThat(user.isEmailVerified()).isFalse();
    }

    @Test
    void rejectsSendingToAnAlreadyVerifiedAddress() {
        givenUser();
        user.setEmailVerified(true);

        assertThatThrownBy(() -> service.sendVerificationEmail(USER_ID))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Email is already verified");

        verifyNoInteractions(tokens, mail);
    }

    @Test
    void rejectsSendingToAnUnknownUser() {
        assertThatThrownBy(() -> service.sendVerificationEmail(USER_ID))
                .isInstanceOf(InvalidCredentialsException.class).hasMessage("User not found");

        verifyNoInteractions(tokens, mail);
    }

    @Test
    void requestsChangeAtTheNormalizedAddressWithoutChangingTheAccountYet() {
        givenCorrectPassword();
        Instant before = Instant.now();

        service.requestEmailChange(USER_ID, changeTo("MAYA.NEW@EXAMPLE.COM"));

        verify(users).existsByEmail(NEW_EMAIL);
        assertIssuedToken(NEW_EMAIL, NEW_EMAIL, before, Instant.now());
        assertThat(user.getEmail()).isEqualTo(EMAIL);
        verify(users, never()).save(any());
    }

    @Test
    void rejectsChangeWithIncorrectPasswordBeforeCheckingAddress() {
        givenUser();

        assertThatThrownBy(() -> service.requestEmailChange(USER_ID, changeTo(NEW_EMAIL)))
                .isInstanceOf(InvalidCredentialsException.class).hasMessage("Current password is incorrect");

        verify(users, never()).existsByEmail(anyString());
        verifyNoInteractions(tokens, mail);
    }

    @Test
    void rejectsChangingToTheCurrentAddressRegardlessOfCase() {
        givenCorrectPassword();

        assertThatThrownBy(() -> service.requestEmailChange(USER_ID, changeTo("MAYA@EXAMPLE.COM")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("New email must differ from the current email");

        verifyNoInteractions(tokens, mail);
    }

    @Test
    void rejectsChangeWhenNormalizedAddressIsOccupied() {
        givenCorrectPassword();
        when(users.existsByEmail(NEW_EMAIL)).thenReturn(true);

        assertThatThrownBy(() -> service.requestEmailChange(USER_ID, changeTo(NEW_EMAIL)))
                .isInstanceOf(DuplicateUserException.class).hasMessage("Email already registered: " + NEW_EMAIL);

        verifyNoInteractions(tokens, mail);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = NEW_EMAIL)
    void confirmsCurrentOrPendingAddressAndConsumesTheToken(String pendingAddress) {
        givenUser();
        AuthEmailVerification token = givenToken(pendingAddress);
        Instant before = Instant.now();

        service.verifyEmail(RAW_TOKEN);

        Instant after = Instant.now();
        assertThat(user.getEmail()).isEqualTo(pendingAddress == null ? EMAIL : NEW_EMAIL);
        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getEmailVerifiedAt()).isBetween(before, after);
        assertThat(token.getUsedAt()).isBetween(before, after);
        var order = inOrder(users, tokens);
        order.verify(users).save(user);
        order.verify(tokens).save(token);
    }

    @Test
    void rejectsEmailTakenAfterTheChangeWasRequested() {
        givenUser();
        AuthEmailVerification token = givenToken(NEW_EMAIL);
        when(users.existsByEmail(NEW_EMAIL)).thenReturn(true);

        assertThatThrownBy(() -> service.verifyEmail(RAW_TOKEN))
                .isInstanceOf(DuplicateUserException.class).hasMessage("Email already registered: " + NEW_EMAIL);

        assertThat(user.getEmail()).isEqualTo(EMAIL);
        assertThat(token.getUsedAt()).isNull();
        verify(users, never()).save(any());
        verify(tokens, never()).save(any());
    }

    @Test
    void rejectsAnUnknownToken() {
        assertInvalidToken("Invalid or expired verification token");
        verify(tokens).findByTokenHash(digest(RAW_TOKEN));
    }

    @Test
    void rejectsAUsedToken() {
        givenToken(null).setUsedAt(Instant.now());

        assertInvalidToken("Verification token has already been used");
    }

    @Test
    void rejectsAnExpiredToken() {
        givenToken(null).setExpiresAt(Instant.now().minusSeconds(60));

        assertInvalidToken("Verification token has expired");
    }

    @Test
    void deletesExpiredTokensUsingTheCurrentCutoff() {
        Instant before = Instant.now();

        service.deleteExpiredTokens();

        Instant after = Instant.now();
        var cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(tokens).deleteExpired(cutoff.capture());
        assertThat(cutoff.getValue()).isBetween(before, after);
    }

    @Test
    void propagatesDeliveryFailureToTheCaller() {
        givenUser();
        var failure = new IllegalStateException("Mail unavailable");
        doThrow(failure).when(mail).sendVerificationEmail(eq(EMAIL), anyString());

        assertThatThrownBy(() -> service.sendVerificationEmail(USER_ID)).isSameAs(failure);
    }

    private void givenUser() {
        when(users.findById(USER_ID)).thenReturn(Optional.of(user));
    }

    private void givenCorrectPassword() {
        givenUser();
        when(encoder.matches(PASSWORD, PASSWORD_HASH)).thenReturn(true);
    }

    private static ChangeEmailRequest changeTo(String email) {
        var request = new ChangeEmailRequest();
        request.setNewEmail(email);
        request.setCurrentPassword(PASSWORD);
        return request;
    }

    private AuthEmailVerification givenToken(String pendingAddress) {
        var token = new AuthEmailVerification();
        token.setUserId(USER_ID);
        token.setNewEmail(pendingAddress);
        token.setExpiresAt(Instant.now().plusSeconds(3600));
        when(tokens.findByTokenHash(digest(RAW_TOKEN))).thenReturn(Optional.of(token));
        return token;
    }

    private void assertInvalidToken(String message) {
        assertThatThrownBy(() -> service.verifyEmail(RAW_TOKEN))
                .isInstanceOf(InvalidCredentialsException.class).hasMessage(message);
        verifyNoInteractions(users, mail);
        verify(tokens, never()).save(any());
    }

    private void assertIssuedToken(String recipient, String pendingAddress, Instant before, Instant after) {
        var record = ArgumentCaptor.forClass(AuthEmailVerification.class);
        var rawToken = ArgumentCaptor.forClass(String.class);
        var order = inOrder(tokens, mail);
        order.verify(tokens).invalidateActiveTokens(eq(USER_ID),
                argThat(cutoff -> !cutoff.isBefore(before) && !cutoff.isAfter(after)));
        order.verify(tokens).save(record.capture());
        order.verify(mail).sendVerificationEmail(eq(recipient), rawToken.capture());
        assertThat(Base64.getUrlDecoder().decode(rawToken.getValue())).hasSize(32);
        assertThat(record.getValue().getTokenHash()).isEqualTo(digest(rawToken.getValue()));
        assertThat(record.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(record.getValue().getNewEmail()).isEqualTo(pendingAddress);
        assertThat(record.getValue().getUsedAt()).isNull();
        assertThat(record.getValue().getExpiresAt()).isBetween(
                before.plus(Duration.ofHours(24)), after.plus(Duration.ofHours(24)));
    }

    private static String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
