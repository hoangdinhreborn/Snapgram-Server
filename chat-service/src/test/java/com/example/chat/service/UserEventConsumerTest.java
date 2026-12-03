package com.example.chat.service;

import com.example.chat.client.AuthServiceClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class UserEventConsumerTest {

    private static final UUID BLOCKER = new UUID(0, 1);
    private static final UUID BLOCKED = new UUID(0, 2);
    private static final String BLOCK_EVENT = """
            {"eventType":"USER_BLOCKED","blockerId":"%s","blockedId":"%s"}
            """.formatted(BLOCKER, BLOCKED);

    @Mock private AuthServiceClient auth;

    @Test
    void evictsCacheForDirectBlockPayload() {
        consume(BLOCK_EVENT);

        verify(auth).evictBlockCache(BLOCKER, BLOCKED);
    }

    @Test
    void evictsCacheForEnvelopedUnblockPayload() {
        consume("{\"data\":" + BLOCK_EVENT.replace("USER_BLOCKED", "USER_UNBLOCKED") + "}");

        verify(auth).evictBlockCache(BLOCKER, BLOCKED);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "{", "{}", "{\"eventType\":\"USER_CREATED\"}",
            "{\"eventType\":\"USER_BLOCKED\",\"blockerId\":\"00000000-0000-0000-0000-000000000001\"}",
            "{\"eventType\":\"USER_UNBLOCKED\",\"blockedId\":\"00000000-0000-0000-0000-000000000002\"}",
            "{\"eventType\":\"USER_BLOCKED\",\"blockerId\":\"invalid\",\"blockedId\":\"00000000-0000-0000-0000-000000000002\"}"
    })
    void ignoresUnsupportedOrMalformedEventsWithoutEvictingCache(String payload) {
        assertThatCode(() -> consume(payload)).doesNotThrowAnyException();

        verifyNoInteractions(auth);
    }

    @Test
    void listenerHandlesCacheEvictionFailure() {
        doThrow(new IllegalStateException("cache unavailable")).when(auth).evictBlockCache(BLOCKER, BLOCKED);

        assertThatCode(() -> consume(BLOCK_EVENT)).doesNotThrowAnyException();

        verify(auth).evictBlockCache(BLOCKER, BLOCKED);
    }

    private void consume(String payload) {
        new UserEventConsumer(auth, new ObjectMapper()).consumeUserEvent(
                new ConsumerRecord<>("user.events", 0, 0, null, payload));
    }
}
