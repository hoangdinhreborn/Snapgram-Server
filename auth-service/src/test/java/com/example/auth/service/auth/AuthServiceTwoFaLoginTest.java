package com.example.auth.service.auth;

import com.example.auth.dto.auth.AuthResponse;
import com.example.auth.dto.auth.TwoFaLoginRequest;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.AccountBannedException;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.exception.TwoFaException;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.RoleService;
import com.example.auth.service.TwoFaService;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.example.auth.service.auth.AuthTestData.maya;
import static com.example.auth.service.auth.AuthTokenTestSupport.assertFullTokens;
import static com.example.auth.service.auth.AuthTokenTestSupport.stubTokenMetadata;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTwoFaLoginTest {
    private static final UUID USER_ID = UUID.fromString("39965317-341c-49fb-b232-e2720e135764");
    private static final String TEMP_TOKEN = "pending-2fa-token";
    private static final String TOTP = "862041";
    private static final String BACKUP = "9F67-A02C";
    private static final List<String> ROLES = List.of("USER");
    private static final List<String> PERMISSIONS = List.of("profile:read");

    @Mock private AuthUserRepository userRepository;
    @Mock private AuthRefreshTokenRepository refreshTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private RoleService roleService;
    @Mock private TwoFaService twoFaService;

    @InjectMocks private AuthService authService;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = maya(USER_ID);
    }

    @Test
    void twoFaRequiresAtLeastOneCode() {
        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(null, null)))
                .isInstanceOf(TwoFaException.class)
                .hasMessage("Either totpCode or backupCode is required");

        verifyNoInteractions(jwtService, userRepository, twoFaService, refreshTokenRepository);
    }

    @Test
    void twoFaRejectsInvalidOrExpiredTempToken() {
        when(jwtService.isTempToken(TEMP_TOKEN)).thenReturn(false);

        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(TOTP, null)))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid or expired temp token");

        verify(jwtService, never()).getUserId(TEMP_TOKEN);
        verifyNoInteractions(userRepository, twoFaService, refreshTokenRepository);
    }

    @Test
    void twoFaTranslatesTempTokenClaimFailure() {
        when(jwtService.isTempToken(TEMP_TOKEN)).thenReturn(true);
        when(jwtService.getUserId(TEMP_TOKEN)).thenThrow(new JwtException("Unreadable subject"));

        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(TOTP, null)))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid temp token");

        verifyNoInteractions(userRepository, twoFaService, refreshTokenRepository);
    }

    @Test
    void twoFaRejectsMissingUser() {
        stubTempToken();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(TOTP, null)))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("User not found");

        verifyNoInteractions(twoFaService, refreshTokenRepository);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "Spam reports")
    void twoFaRejectsBannedUser(String reason) {
        stubTwoFaUser();
        user.setBanned(true);
        user.setBanReason(reason);

        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(TOTP, null)))
                .isInstanceOf(AccountBannedException.class)
                .hasMessage(reason == null ? "Account has been banned" : "Account has been banned: " + reason);

        verifyNoInteractions(twoFaService, refreshTokenRepository);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = " ")
    void twoFaRejectsBlankTotpWithAbsentOrBlankBackupWithoutVerifyingThem(String backup) {
        stubTwoFaUser();

        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(" ", backup)))
                .isInstanceOf(TwoFaException.class)
                .hasMessage("Invalid TOTP code or backup code");

        verifyNoInteractions(twoFaService, refreshTokenRepository);
    }

    @Test
    void twoFaRejectsIncorrectTotpWithoutTryingBackup() {
        stubTwoFaUser();
        when(twoFaService.verifyForLogin(user, TOTP)).thenReturn(false);

        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(TOTP, BACKUP)))
                .isInstanceOf(TwoFaException.class)
                .hasMessage("Invalid TOTP code or backup code");

        verify(twoFaService, never()).verifyBackupCodeForLogin(user, BACKUP);
        verifyNoInteractions(refreshTokenRepository);
    }

    @Test
    void twoFaRejectsIncorrectBackupCode() {
        stubTwoFaUser();
        when(twoFaService.verifyBackupCodeForLogin(user, BACKUP)).thenReturn(false);

        assertThatThrownBy(() -> authService.loginWith2Fa(twoFaRequest(null, BACKUP)))
                .isInstanceOf(TwoFaException.class)
                .hasMessage("Invalid TOTP code or backup code");

        verify(twoFaService, never()).verifyForLogin(eq(user), any());
        verifyNoInteractions(refreshTokenRepository);
    }

    @Test
    void twoFaIssuesTokensAfterTotpVerification() {
        stubTwoFaUser();
        when(twoFaService.verifyForLogin(user, TOTP)).thenReturn(true);
        stubTokensForExistingUser();

        AuthResponse response = authService.loginWith2Fa(twoFaRequest(TOTP, BACKUP));

        assertFullTokens(response, USER_ID, refreshTokenRepository);

        verify(twoFaService, never()).verifyBackupCodeForLogin(user, BACKUP);
    }

    @Test
    void twoFaIssuesTokensAfterBackupCodeVerification() {
        stubTwoFaUser();
        when(twoFaService.verifyBackupCodeForLogin(user, BACKUP)).thenReturn(true);
        stubTokensForExistingUser();

        AuthResponse response = authService.loginWith2Fa(twoFaRequest(" ", BACKUP));

        assertFullTokens(response, USER_ID, refreshTokenRepository);

        verify(twoFaService, never()).verifyForLogin(eq(user), any());
    }

    private TwoFaLoginRequest twoFaRequest(String totp, String backup) {
        TwoFaLoginRequest request = new TwoFaLoginRequest();
        request.setTempToken(TEMP_TOKEN);
        request.setTotpCode(totp);
        request.setBackupCode(backup);
        return request;
    }

    private void stubTempToken() {
        when(jwtService.isTempToken(TEMP_TOKEN)).thenReturn(true);
        when(jwtService.getUserId(TEMP_TOKEN)).thenReturn(USER_ID);
    }

    private void stubTwoFaUser() {
        stubTempToken();
        user.setTwoFaEnabled(true);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
    }

    private void stubRoles(List<String> roles) {
        when(roleService.getUserRoles(USER_ID)).thenReturn(roles);
        when(roleService.getUserPermissions(USER_ID)).thenReturn(PERMISSIONS);
    }

    private void stubTokensForExistingUser() {
        stubRoles(ROLES);
        when(jwtService.generateAccessToken(user, ROLES, PERMISSIONS)).thenReturn("access-token");
        when(jwtService.generateRefreshToken(user)).thenReturn("refresh-token");
        stubTokenMetadata(jwtService);
    }
}
