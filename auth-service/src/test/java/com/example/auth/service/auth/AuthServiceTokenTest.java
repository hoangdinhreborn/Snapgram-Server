package com.example.auth.service.auth;

import com.example.auth.dto.auth.AuthResponse;
import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.AccountBannedException;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.RoleService;
import com.example.auth.service.TokenBlacklistService;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.example.auth.service.auth.AuthTestData.maya;
import static com.example.auth.service.auth.AuthTestData.refreshRequest;
import static com.example.auth.service.auth.AuthTestData.storedRefreshToken;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTokenTest {
    private static final UUID USER_ID = UUID.fromString("ca6daf44-c84b-45a4-b797-71a020aec47d");
    private static final String OLD_REFRESH = "old-refresh-token";
    private static final String OLD_JTI = "old-refresh-jti";
    private static final String ACCESS = "access-token";
    private static final String ACCESS_JTI = "access-jti";
    private static final String NEW_REFRESH = "replacement-refresh-token";
    private static final String NEW_JTI = "replacement-refresh-jti";

    @Mock private AuthUserRepository userRepository;
    @Mock private AuthRefreshTokenRepository refreshTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private RoleService roleService;
    @Mock private TokenBlacklistService tokenBlacklistService;

    @InjectMocks private AuthService authService;

    private AuthUser user;
    private AuthRefreshToken storedToken;

    @BeforeEach
    void setUp() {
        user = maya(USER_ID);
        storedToken = storedRefreshToken(USER_ID, OLD_JTI, Instant.now().plusSeconds(3600));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = ACCESS)
    void refreshRejectsMissingOrWrongTokenType(String token) {
        when(jwtService.isRefreshToken(token)).thenReturn(false);

        assertRefreshRejected(token, "Invalid refresh token");

        verify(jwtService, never()).getUserId(token);
        verifyNoInteractions(refreshTokenRepository, userRepository);
    }

    @Test
    void refreshTranslatesJwtFailure() {
        when(jwtService.isRefreshToken(OLD_REFRESH)).thenReturn(true);
        when(jwtService.getUserId(OLD_REFRESH)).thenThrow(new JwtException("Expired JWT"));

        assertRefreshRejected(OLD_REFRESH, "Invalid refresh token");

        verifyNoInteractions(refreshTokenRepository, userRepository);
    }

    @Test
    void refreshRejectsMissingStoredToken() {
        stubRefreshClaims();
        when(refreshTokenRepository.findByJti(OLD_JTI)).thenReturn(Optional.empty());

        assertRefreshRejected(OLD_REFRESH, "Refresh token not found");

        verifyNoInteractions(userRepository);
    }

    @Test
    void refreshRejectsRevokedToken() {
        stubStoredRefreshToken();
        Instant revokedAt = Instant.now().minusSeconds(60);
        storedToken.setRevokedAt(revokedAt);

        assertRefreshRejected(OLD_REFRESH, "Refresh token has been revoked");

        assertThat(storedToken.getRevokedAt()).isEqualTo(revokedAt);
        verifyNoInteractions(userRepository);
    }

    @Test
    void refreshRejectsExpiredStoredToken() {
        stubStoredRefreshToken();
        storedToken.setExpiresAt(Instant.now().minusSeconds(60));

        assertRefreshRejected(OLD_REFRESH, "Refresh token has expired");

        verifyNoInteractions(userRepository);
    }

    @Test
    void refreshRejectsTokenForMissingUser() {
        stubStoredRefreshToken();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertRefreshRejected(OLD_REFRESH, "User not found");

        assertThat(storedToken.getRevokedAt()).isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "Spam reports")
    void refreshRejectsBannedUserWithoutRotatingToken(String reason) {
        stubStoredRefreshToken();
        user.setBanned(true);
        user.setBanReason(reason);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> authService.refreshToken(refreshRequest(OLD_REFRESH)))
                .isInstanceOf(AccountBannedException.class)
                .hasMessage(reason == null ? "Account has been banned" : "Account has been banned: " + reason);

        assertThat(storedToken.getRevokedAt()).isNull();
        verify(refreshTokenRepository, never()).save(any());
        verify(jwtService, never()).generateRefreshToken(any());
    }

    @Test
    void refreshRevokesOldTokenBeforePersistingReplacement() {
        stubStoredRefreshToken();
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        List<String> roles = List.of("USER");
        List<String> permissions = List.of("profile:read");
        when(roleService.getUserRoles(USER_ID)).thenReturn(roles);
        when(roleService.getUserPermissions(USER_ID)).thenReturn(permissions);
        when(jwtService.generateAccessToken(user, roles, permissions)).thenReturn(ACCESS);
        when(jwtService.generateRefreshToken(user)).thenReturn(NEW_REFRESH);
        when(jwtService.getJti(NEW_REFRESH)).thenReturn(NEW_JTI);
        Instant accessExpiry = Instant.now().plusSeconds(900);
        Instant refreshExpiry = Instant.now().plusSeconds(604800);
        when(jwtService.getExpiration(ACCESS)).thenReturn(accessExpiry);
        when(jwtService.getExpiration(NEW_REFRESH)).thenReturn(refreshExpiry);
        Instant before = Instant.now();

        AuthResponse response = authService.refreshToken(refreshRequest(OLD_REFRESH));

        Instant after = Instant.now();
        assertThat(storedToken.getRevokedAt()).isBetween(before, after);
        ArgumentCaptor<AuthRefreshToken> replacement = ArgumentCaptor.forClass(AuthRefreshToken.class);
        var order = inOrder(refreshTokenRepository, jwtService);
        order.verify(refreshTokenRepository).save(storedToken);
        order.verify(jwtService).generateRefreshToken(user);
        order.verify(refreshTokenRepository).save(replacement.capture());

        AuthRefreshToken saved = replacement.getValue();
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getJti()).isEqualTo(NEW_JTI);
        assertThat(saved.getExpiresAt()).isEqualTo(refreshExpiry);
        assertThat(saved.getCreatedAt()).isBetween(before, after);
        assertThat(saved.getRevokedAt()).isNull();
        assertThat(saved.getTokenHash()).isEqualTo("5e72894128f4a4dd973f5503a205e0ca94f43ba4583499663cc907af04201f37");

        assertThat(response.getAccessToken()).isEqualTo(ACCESS);
        assertThat(response.getRefreshToken()).isEqualTo(NEW_REFRESH);
        assertThat(response.getTokenType()).isEqualTo("Bearer");
        assertThat(response.getExpiresIn()).isBetween(
                accessExpiry.getEpochSecond() - after.getEpochSecond(),
                accessExpiry.getEpochSecond() - before.getEpochSecond());
        assertThat(response.getUser().getId()).isEqualTo(USER_ID.toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void verifyTokenChecksBlacklistAfterParsingAccessToken(boolean blacklisted) {
        when(jwtService.isAccessToken(ACCESS)).thenReturn(true);
        when(jwtService.getJti(ACCESS)).thenReturn(ACCESS_JTI);
        when(tokenBlacklistService.isBlacklisted(ACCESS_JTI)).thenReturn(blacklisted);

        assertThat(authService.verifyToken(ACCESS)).isEqualTo(!blacklisted);

        var order = inOrder(jwtService, tokenBlacklistService);
        order.verify(jwtService).parseToken(ACCESS);
        order.verify(tokenBlacklistService).isBlacklisted(ACCESS_JTI);
    }

    @Test
    void verifyTokenRejectsNonAccessToken() {
        when(jwtService.isAccessToken(OLD_REFRESH)).thenReturn(false);

        assertThat(authService.verifyToken(OLD_REFRESH)).isFalse();

        verify(jwtService, never()).parseToken(OLD_REFRESH);
        verifyNoInteractions(tokenBlacklistService);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void verifyTokenReturnsFalseWhenParsingFails(boolean invalidArgument) {
        when(jwtService.isAccessToken(ACCESS)).thenReturn(true);
        RuntimeException failure = invalidArgument
                ? new IllegalArgumentException("Invalid JWT input")
                : new JwtException("Malformed JWT");
        when(jwtService.parseToken(ACCESS)).thenThrow(failure);

        assertThat(authService.verifyToken(ACCESS)).isFalse();

        verifyNoInteractions(tokenBlacklistService);
    }

    @Test
    void verifyTokenReturnsFalseWhenTokenIsNull() {
        when(jwtService.isAccessToken(null)).thenReturn(false);

        assertThat(authService.verifyToken(null)).isFalse();

        verify(jwtService, never()).parseToken(null);
        verifyNoInteractions(tokenBlacklistService);
    }

    @Test
    void getUserFromTokenMapsProfileAndDefaultsMissingRole() {
        user.setRole(null);
        when(jwtService.getUserId(ACCESS)).thenReturn(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        AuthResponse.UserDto profile = authService.getUserFromToken(ACCESS);

        assertThat(profile.getId()).isEqualTo(USER_ID.toString());
        assertThat(profile.getUsername()).isEqualTo("maya");
        assertThat(profile.getEmail()).isEqualTo("maya@example.com");
        assertThat(profile.getDisplayName()).isEqualTo("Maya Nguyen");
        assertThat(profile.getRole()).isEqualTo("USER");
        verifyNoInteractions(refreshTokenRepository);
    }

    @Test
    void getUserFromTokenRejectsMissingUser() {
        when(jwtService.getUserId(ACCESS)).thenReturn(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.getUserFromToken(ACCESS))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("User not found");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "malformed-token")
    void getUserFromTokenTranslatesJwtAndArgumentErrors(String token) {
        RuntimeException failure = token == null
                ? new IllegalArgumentException("Token required")
                : new JwtException("Malformed JWT");
        when(jwtService.getUserId(token)).thenThrow(failure);

        assertThatThrownBy(() -> authService.getUserFromToken(token))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid token");

        verifyNoInteractions(userRepository);
    }

    private void stubRefreshClaims() {
        when(jwtService.isRefreshToken(OLD_REFRESH)).thenReturn(true);
        when(jwtService.getUserId(OLD_REFRESH)).thenReturn(USER_ID);
        when(jwtService.getJti(OLD_REFRESH)).thenReturn(OLD_JTI);
    }

    private void stubStoredRefreshToken() {
        stubRefreshClaims();
        when(refreshTokenRepository.findByJti(OLD_JTI)).thenReturn(Optional.of(storedToken));
    }

    private void assertRefreshRejected(String token, String message) {
        assertThatThrownBy(() -> authService.refreshToken(refreshRequest(token)))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage(message);

        verify(refreshTokenRepository, never()).save(any());
        verify(jwtService, never()).generateRefreshToken(any());
    }
}
