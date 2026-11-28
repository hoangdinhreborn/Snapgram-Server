package com.example.auth.service.auth;

import com.example.auth.dto.auth.TwoFaDisableRequest;
import com.example.auth.dto.auth.TwoFaEnableRequest;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.TwoFaException;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.service.TwoFaService;
import dev.samstevens.totp.exceptions.QrGenerationException;
import dev.samstevens.totp.qr.QrData;
import dev.samstevens.totp.qr.ZxingPngQrGenerator;
import dev.samstevens.totp.time.SystemTimeProvider;
import org.apache.commons.codec.binary.Base32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedConstruction;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TwoFaServiceTest {
    private static final UUID USER_ID = UUID.fromString("83e474f1-e8b2-46dc-80bf-845a3d79a86a");
    // Public RFC 6238 Appendix B SHA-1 test vector, encoded in Base32 for the TOTP library.
    private static final String RFC_TOTP_TEST_KEY = new Base32()
            .encodeToString("1234567890".repeat(2).getBytes(StandardCharsets.US_ASCII));
    private static final String VALID_TOTP = "287082";
    private static final String BACKUP = "A1B2-C3D4";

    @Mock private AuthUserRepository users;
    @Mock private PasswordEncoder encoder;
    @InjectMocks private TwoFaService service;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = new AuthUser();
        user.setId(USER_ID);
        user.setEmail("maya@example.com");
    }

    @Test
    void setupPersistsTheSecretAndReturnsProvisioningData() {
        givenUser();

        var response = service.setup(USER_ID);

        assertThat(response.getSecret()).isNotBlank().isEqualTo(user.getTotpSecret());
        assertThat(response.getOtpAuthUrl()).startsWith("otpauth://totp/")
                .contains("secret=" + response.getSecret(), "issuer=Snapgram", "digits=6", "period=30");
        String png = response.getQrCodeBase64();
        assertThat(png).startsWith("data:image/png;base64,");
        assertThat(Base64.getDecoder().decode(png.substring(png.indexOf(',') + 1)))
                .startsWith((byte) 0x89, (byte) 0x50, (byte) 0x4e, (byte) 0x47);
        assertThat(user.isTwoFaEnabled()).isFalse();
        verify(users).save(user);
    }

    @Test
    void setupStillReturnsProvisioningUriWhenQrGenerationFails() {
        givenUser();
        try (var qr = mockConstruction(ZxingPngQrGenerator.class, (generator, context) ->
                when(generator.generate(any(QrData.class)))
                        .thenThrow(new QrGenerationException("No PNG", new IllegalStateException("Encoder failed"))))) {
            var response = service.setup(USER_ID);

            assertThat(response.getQrCodeBase64()).isNull();
            assertThat(response.getOtpAuthUrl()).contains("secret=" + user.getTotpSecret());
            verify(users).save(user);
        }
    }

    @Test
    void setupRejectsUnknownUser() {
        when(users.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.setup(USER_ID)).isInstanceOf(UserNotFoundException.class)
                .hasMessage("User not found");

        verify(users, never()).save(any());
    }

    @Test
    void enableStoresEncodedBackupCodesAndReturnsTheOriginalCodes() {
        givenUser();
        user.setTotpSecret(RFC_TOTP_TEST_KEY);
        when(encoder.encode(anyString())).thenAnswer(call -> "hash:" + call.getArgument(0));

        try (var clock = fixedTotpClock()) {
            var response = service.enable(USER_ID, enableRequest(VALID_TOTP));

            assertThat(response.getBackupCodes()).hasSize(8)
                    .allSatisfy(code -> assertThat(code).matches("[A-F0-9]{4}-[A-F0-9]{4}"));
            assertThat(user.getBackupCodesHash()).isEqualTo(String.join(",",
                    response.getBackupCodes().stream().map(code -> "hash:" + code).toList()));
            assertThat(user.isTwoFaEnabled()).isTrue();
            verify(encoder, times(8)).encode(anyString());
            verify(users).save(user);
        }
    }

    @Test
    void enableRejectsAnAlreadyEnabledAccount() {
        givenUser();
        user.setTwoFaEnabled(true);

        assertEnableRejected("Two-factor authentication is already enabled");
    }

    @Test
    void enableRequiresAnExistingSecret() {
        givenUser();

        assertEnableRejected("2FA setup has not been initiated. Call /2fa/setup first");
    }

    @Test
    void enableRejectsAnIncorrectTotp() {
        givenUser();
        user.setTotpSecret(RFC_TOTP_TEST_KEY);
        try (var clock = fixedTotpClock()) {
            assertThatThrownBy(() -> service.enable(USER_ID, enableRequest("000000")))
                    .isInstanceOf(TwoFaException.class).hasMessage("Invalid TOTP code");
        }

        assertThat(user.isTwoFaEnabled()).isFalse();
        verifyNoInteractions(encoder);
        verify(users, never()).save(any());
    }

    @Test
    void disableWithTotpClearsAllTwoFactorCredentials() {
        givenEnabledUser();
        try (var clock = fixedTotpClock()) {
            service.disable(USER_ID, disableRequest(VALID_TOTP, BACKUP));
        }

        assertClearedCredentials();
        verifyNoInteractions(encoder);
        verify(users).save(user);
    }

    @Test
    void disableAcceptsBackupCodeWhenTotpIsBlank() {
        givenEnabledUser();
        when(encoder.matches(BACKUP, "hash")).thenReturn(true);

        service.disable(USER_ID, disableRequest(" ", BACKUP));

        assertClearedCredentials();
        verify(users, times(2)).save(user);
    }

    @Test
    void disableRejectsAnAccountWithoutTwoFactorAuthentication() {
        givenUser();

        assertThatThrownBy(() -> service.disable(USER_ID, disableRequest(null, null)))
                .isInstanceOf(TwoFaException.class).hasMessage("Two-factor authentication is not enabled");

        verify(users, never()).save(any());
    }

    @ParameterizedTest
    @CsvSource({" , ", "' ', ' '"})
    void disableRejectsMissingOrBlankCredentials(String totp, String backup) {
        givenEnabledUser();

        assertThatThrownBy(() -> service.disable(USER_ID, disableRequest(totp, backup)))
                .isInstanceOf(TwoFaException.class).hasMessage("Invalid TOTP code or backup code");

        assertThat(user.isTwoFaEnabled()).isTrue();
        assertThat(user.getTotpSecret()).isEqualTo(RFC_TOTP_TEST_KEY);
        assertThat(user.getBackupCodesHash()).isEqualTo("hash");
        verifyNoInteractions(encoder);
        verify(users, never()).save(any());
    }

    @Test
    void verifyForLoginChecksTheCurrentTotp() {
        user.setTotpSecret(RFC_TOTP_TEST_KEY);
        try (var clock = fixedTotpClock()) {
            assertThat(service.verifyForLogin(user, VALID_TOTP)).isTrue();
            assertThat(service.verifyForLogin(user, "000000")).isFalse();
        }

        verifyNoInteractions(users, encoder);
    }

    @Test
    void backupLoginConsumesTheMatchingHashAndRejectsReplay() {
        user.setBackupCodesHash(", other-hash , match-hash ");
        when(encoder.matches(BACKUP, "other-hash")).thenReturn(false);
        when(encoder.matches(BACKUP, "match-hash")).thenReturn(true);

        assertThat(service.verifyBackupCodeForLogin(user, " " + BACKUP + " ")).isTrue();
        assertThat(user.getBackupCodesHash()).isEqualTo(", other-hash ");
        assertThat(service.verifyBackupCodeForLogin(user, BACKUP)).isFalse();
        verify(users).save(user);
    }

    @Test
    void backupLoginRejectsAnAccountWithNoStoredCodes() {
        assertThat(service.verifyBackupCodeForLogin(user, BACKUP)).isFalse();

        verifyNoInteractions(users, encoder);
    }

    private MockedConstruction<SystemTimeProvider> fixedTotpClock() {
        return mockConstruction(SystemTimeProvider.class,
                (clock, context) -> when(clock.getTime()).thenReturn(59L));
    }

    private void givenUser() {
        when(users.findById(USER_ID)).thenReturn(Optional.of(user));
    }

    private void givenEnabledUser() {
        givenUser();
        user.setTwoFaEnabled(true);
        user.setTotpSecret(RFC_TOTP_TEST_KEY);
        user.setBackupCodesHash("hash");
    }

    private void assertEnableRejected(String message) {
        assertThatThrownBy(() -> service.enable(USER_ID, enableRequest(VALID_TOTP)))
                .isInstanceOf(TwoFaException.class).hasMessage(message);
        verifyNoInteractions(encoder);
        verify(users, never()).save(any());
    }

    private void assertClearedCredentials() {
        assertThat(user.isTwoFaEnabled()).isFalse();
        assertThat(user.getTotpSecret()).isNull();
        assertThat(user.getBackupCodesHash()).isNull();
    }

    private static TwoFaEnableRequest enableRequest(String code) {
        TwoFaEnableRequest request = new TwoFaEnableRequest();
        request.setTotpCode(code);
        return request;
    }

    private static TwoFaDisableRequest disableRequest(String totp, String backup) {
        TwoFaDisableRequest request = new TwoFaDisableRequest();
        request.setTotpCode(totp);
        request.setBackupCode(backup);
        return request;
    }
}
