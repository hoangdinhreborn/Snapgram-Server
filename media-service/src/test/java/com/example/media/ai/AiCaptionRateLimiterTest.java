package com.example.media.ai;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AiCaptionRateLimiterTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private AiCaptionRateLimiter rateLimiter;

    @BeforeEach
    void setUp() {
        rateLimiter = new AiCaptionRateLimiter(redisTemplate);
    }

    private void stubRedisValueOperations() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    @DisplayName("Within limit (1st call of the minute): should consume and set TTL")
    void checkAndConsume_WithinLimit_ShouldSucceed() {
        stubRedisValueOperations();
        UUID userId = UUID.randomUUID();
        when(valueOperations.increment("ai-caption:rl:min:" + userId)).thenReturn(1L);
        when(valueOperations.increment("ai-caption:rl:day:" + userId)).thenReturn(1L);

        rateLimiter.checkAndConsume(userId);

        verify(redisTemplate).expire(eq("ai-caption:rl:min:" + userId), any(java.time.Duration.class));
        verify(redisTemplate).expire(eq("ai-caption:rl:day:" + userId), any(java.time.Duration.class));
    }

    @Test
    @DisplayName("Exceed minute rate limit (6th call): should throw RateLimitExceededException with retry-after")
    void checkAndConsume_ExceedMinuteLimit_ShouldThrowRateLimitExceeded() {
        stubRedisValueOperations();
        UUID userId = UUID.randomUUID();
        when(valueOperations.increment("ai-caption:rl:min:" + userId)).thenReturn(6L);
        when(redisTemplate.getExpire("ai-caption:rl:min:" + userId)).thenReturn(45L);

        assertThatThrownBy(() -> rateLimiter.checkAndConsume(userId))
                .isInstanceOf(RateLimitExceededException.class)
                .satisfies(ex -> {
                    RateLimitExceededException rle = (RateLimitExceededException) ex;
                    assertThat(rle.getRetryAfterSeconds()).isEqualTo(45L);
                    assertThat(rle.getMessage()).contains("5 lần/phút");
                });
    }

    @Test
    @DisplayName("Exceed daily rate limit (51st call): should throw RateLimitExceededException")
    void checkAndConsume_ExceedDailyLimit_ShouldThrowRateLimitExceeded() {
        stubRedisValueOperations();
        UUID userId = UUID.randomUUID();
        when(valueOperations.increment("ai-caption:rl:min:" + userId)).thenReturn(2L);
        when(valueOperations.increment("ai-caption:rl:day:" + userId)).thenReturn(51L);
        when(redisTemplate.getExpire("ai-caption:rl:day:" + userId)).thenReturn(7200L);

        assertThatThrownBy(() -> rateLimiter.checkAndConsume(userId))
                .isInstanceOf(RateLimitExceededException.class)
                .satisfies(ex -> {
                    RateLimitExceededException rle = (RateLimitExceededException) ex;
                    assertThat(rle.getRetryAfterSeconds()).isEqualTo(7200L);
                    assertThat(rle.getMessage()).contains("50 lần");
                });
    }

    @Test
    @DisplayName("Redis exception should fail-open and not block user")
    void checkAndConsume_RedisThrowsException_ShouldFailOpen() {
        stubRedisValueOperations();
        UUID userId = UUID.randomUUID();
        when(valueOperations.increment(anyString())).thenThrow(new RuntimeException("Redis connection refused"));

        // Should not throw any exception
        rateLimiter.checkAndConsume(userId);
    }


    @Test
    void acceptsLastAllowedRequestWithoutResettingTtl() {
        stubRedisValueOperations();
        UUID userId = UUID.randomUUID();
        String minuteKey = "ai-caption:rl:min:" + userId;
        String dayKey = "ai-caption:rl:day:" + userId;
        when(valueOperations.increment(minuteKey)).thenReturn(5L);
        when(valueOperations.increment(dayKey)).thenReturn(50L);

        rateLimiter.checkAndConsume(userId);

        var order = inOrder(valueOperations);
        order.verify(valueOperations).increment(minuteKey);
        order.verify(valueOperations).increment(dayKey);
        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
        verify(redisTemplate, never()).getExpire(anyString());
    }

    @Test
    void continuesWhenRedisReturnsNoCounts() {
        UUID userId = UUID.randomUUID();
        String minuteKey = "ai-caption:rl:min:" + userId;
        String dayKey = "ai-caption:rl:day:" + userId;
        stubRedisValueOperations();
        when(valueOperations.increment(minuteKey)).thenReturn(null);
        when(valueOperations.increment(dayKey)).thenReturn(null);

        rateLimiter.checkAndConsume(userId);

        verify(valueOperations).increment(minuteKey);
        verify(valueOperations).increment(dayKey);
        verify(redisTemplate, never()).expire(anyString(), any(Duration.class));
        verify(redisTemplate, never()).getExpire(anyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0, -1})
    void suppliesMinuteRetryFallbackAndDoesNotConsumeDailyQuota(Long ttl) {
        stubRedisValueOperations();
        UUID userId = UUID.randomUUID();
        String minuteKey = "ai-caption:rl:min:" + userId;
        when(valueOperations.increment(minuteKey)).thenReturn(6L);
        when(redisTemplate.getExpire(minuteKey)).thenReturn(ttl);

        assertThatThrownBy(() -> rateLimiter.checkAndConsume(userId))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(60L));
        verify(valueOperations, never()).increment("ai-caption:rl:day:" + userId);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(longs = {0, -1})
    void suppliesDailyRetryFallbackWhenExpiryIsMissingOrNotPositive(Long ttl) {
        stubRedisValueOperations();
        UUID userId = UUID.randomUUID();
        String minuteKey = "ai-caption:rl:min:" + userId;
        String dayKey = "ai-caption:rl:day:" + userId;
        when(valueOperations.increment(minuteKey)).thenReturn(2L);
        when(valueOperations.increment(dayKey)).thenReturn(51L);
        when(redisTemplate.getExpire(dayKey)).thenReturn(ttl);

        assertThatThrownBy(() -> rateLimiter.checkAndConsume(userId))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        ex -> assertThat(ex.getRetryAfterSeconds()).isEqualTo(3600L));
    }

    @Test
    void skipsRedisWhenNoUserIdIsAvailable() {
        rateLimiter.checkAndConsume(null);

        verifyNoInteractions(redisTemplate, valueOperations);
    }
}
