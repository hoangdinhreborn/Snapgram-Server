package com.example.auth.service.auth;

import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.TokenBlacklistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static com.example.auth.service.auth.AuthTestData.refreshRequest;
import static com.example.auth.service.auth.AuthTestData.storedRefreshToken;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceLogoutTest {
    private static final UUID USER_ID = UUID.fromString("ca6daf44-c84b-45a4-b797-71a020aec47d");
    private static final String OLD_REFRESH = "old-refresh-token";
    private static final String OLD_JTI = "old-refresh-jti";
    private static final String ACCESS = "access-token";
    private static final String ACCESS_JTI = "access-jti";

    @Mock private AuthRefreshTokenRepository refreshTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private TokenBlacklistService tokenBlacklistService;

    @InjectMocks private AuthService authService;

    private AuthRefreshToken storedToken;

    @BeforeEach
    void setUp() {
        storedToken = storedRefreshToken(USER_ID, OLD_JTI, Instant.now().plusSeconds(3600));
    }

    @Test
    void logoutRevokesStoredRefreshAndBlacklistsAccessForRemainingLifetime() {
        stubLogoutRefresh();
        when(refreshTokenRepository.findByJti(OLD_JTI)).thenReturn(Optional.of(storedToken));
        Instant expiration = stubLogoutAccess();
        Instant before = Instant.now();

        authService.logout(refreshRequest(OLD_REFRESH), ACCESS);

        Instant after = Instant.now();
        verify(refreshTokenRepository).save(storedToken);
        assertThat(storedToken.getRevokedAt()).isBetween(before, after);
        ArgumentCaptor<Long> ttl = ArgumentCaptor.forClass(Long.class);
        verify(tokenBlacklistService).blacklist(eq(ACCESS_JTI), ttl.capture());
        assertThat(ttl.getValue()).isBetween(expiration.getEpochSecond() - after.getEpochSecond(),
                expiration.getEpochSecond() - before.getEpochSecond());
    }

    @ParameterizedTest
    @NullAndEmptySource
    void logoutSkipsAbsentTokens(String token) {
        authService.logout(refreshRequest(token), token);

        verifyNoInteractions(jwtService, refreshTokenRepository, tokenBlacklistService);
    }

    @Test
    void logoutIgnoresTokensOfWrongType() {
        when(jwtService.isRefreshToken(ACCESS)).thenReturn(false);
        when(jwtService.isAccessToken(OLD_REFRESH)).thenReturn(false);

        authService.logout(refreshRequest(ACCESS), OLD_REFRESH);

        verify(jwtService, never()).getJti(anyString());
        verifyNoInteractions(refreshTokenRepository, tokenBlacklistService);
    }

    @Test
    void logoutWithUnknownRefreshJtiDoesNotSave() {
        stubLogoutRefresh();
        when(refreshTokenRepository.findByJti(OLD_JTI)).thenReturn(Optional.empty());

        authService.logout(refreshRequest(OLD_REFRESH), null);

        verify(refreshTokenRepository).findByJti(OLD_JTI);
        verify(refreshTokenRepository, never()).save(any());
        verifyNoInteractions(tokenBlacklistService);
    }

    @Test
    void logoutBlacklistsAccessEvenWhenRefreshRevocationFails() {
        stubLogoutRefresh();
        when(refreshTokenRepository.findByJti(OLD_JTI)).thenThrow(new IllegalStateException("Repository unavailable"));
        stubLogoutAccess();

        assertThatCode(() -> authService.logout(refreshRequest(OLD_REFRESH), ACCESS)).doesNotThrowAnyException();

        verify(tokenBlacklistService).blacklist(eq(ACCESS_JTI), longThat(ttl -> ttl > 0 && ttl <= 900));
    }

    @Test
    void logoutKeepsRefreshRevocationWhenBlacklistFails() {
        stubLogoutRefresh();
        when(refreshTokenRepository.findByJti(OLD_JTI)).thenReturn(Optional.of(storedToken));
        stubLogoutAccess();
        doThrow(new IllegalStateException("Blacklist unavailable"))
                .when(tokenBlacklistService).blacklist(eq(ACCESS_JTI), anyLong());

        assertThatCode(() -> authService.logout(refreshRequest(OLD_REFRESH), ACCESS)).doesNotThrowAnyException();

        assertThat(storedToken.getRevokedAt()).isNotNull();
        verify(refreshTokenRepository).save(storedToken);
        verify(tokenBlacklistService).blacklist(eq(ACCESS_JTI), anyLong());
    }

    private void stubLogoutRefresh() {
        when(jwtService.isRefreshToken(OLD_REFRESH)).thenReturn(true);
        when(jwtService.getJti(OLD_REFRESH)).thenReturn(OLD_JTI);
    }

    private Instant stubLogoutAccess() {
        Instant expiration = Instant.now().plusSeconds(900);
        when(jwtService.isAccessToken(ACCESS)).thenReturn(true);
        when(jwtService.getJti(ACCESS)).thenReturn(ACCESS_JTI);
        when(jwtService.getExpiration(ACCESS)).thenReturn(expiration);
        return expiration;
    }
}
