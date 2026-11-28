package com.example.auth.service.auth;

import com.example.auth.service.TokenBlacklistService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TokenBlacklistServiceTest {
    private static final String JTI = "access-jti-42";
    private static final String KEY = "auth-service:blacklist:" + JTI;

    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> values;
    @InjectMocks private TokenBlacklistService service;

    @ParameterizedTest
    @ValueSource(longs = {1, 900})
    void storesTokenWithExactRemainingLifetime(long ttl) {
        when(redis.opsForValue()).thenReturn(values);

        service.blacklist(JTI, ttl);

        verify(values).set(KEY, "1", Duration.ofSeconds(ttl));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void skipsExpiredTokens(long ttl) {
        service.blacklist(JTI, ttl);

        verifyNoInteractions(redis, values);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(booleans = {true, false})
    void reportsBlacklistMembershipFromRedis(Boolean present) {
        when(redis.hasKey(KEY)).thenReturn(present);

        assertThat(service.isBlacklisted(JTI)).isEqualTo(Boolean.TRUE.equals(present));
    }

    @Test
    void propagatesLookupFailureInsteadOfTreatingItAsACacheMiss() {
        var failure = new IllegalStateException("Redis unavailable");
        when(redis.hasKey(KEY)).thenThrow(failure);

        assertThatThrownBy(() -> service.isBlacklisted(JTI)).isSameAs(failure);
    }
}
