package com.example.auth.service.auth;

import com.example.auth.dto.auth.AuthResponse;
import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.security.JwtService;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

final class AuthTokenTestSupport {
    private AuthTokenTestSupport() {
    }

    static void stubTokenMetadata(JwtService jwtService) {
        when(jwtService.getExpiration("access-token")).thenReturn(Instant.now().plusSeconds(900));
        when(jwtService.getJti("refresh-token")).thenReturn("refresh-jti");
        when(jwtService.getExpiration("refresh-token")).thenReturn(Instant.now().plusSeconds(604800));
    }

    static void assertFullTokens(AuthResponse response, UUID userId,
                                 AuthRefreshTokenRepository refreshTokenRepository) {
        assertThat(response.getAccessToken()).isEqualTo("access-token");
        assertThat(response.getRefreshToken()).isEqualTo("refresh-token");
        assertThat(response.getTokenType()).isEqualTo("Bearer");
        assertThat(response.getExpiresIn()).isPositive().isLessThanOrEqualTo(900L);
        assertThat(response.getUser().getId()).isEqualTo(userId.toString());
        ArgumentCaptor<AuthRefreshToken> refresh = ArgumentCaptor.forClass(AuthRefreshToken.class);
        verify(refreshTokenRepository).save(refresh.capture());
        assertThat(refresh.getValue().getUserId()).isEqualTo(userId);
        assertThat(refresh.getValue().getJti()).isEqualTo("refresh-jti");
    }
}
