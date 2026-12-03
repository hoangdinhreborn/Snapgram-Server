package com.example.chat.messaging;

import com.example.chat.entity.ConversationMember;
import com.example.chat.entity.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatEventPublisherTest {

    private static final UUID SENDER = new UUID(0, 1);
    private static final UUID PARTNER = new UUID(0, 2);
    private static final UUID OTHER = new UUID(0, 3);
    private static final UUID CONVERSATION = new UUID(0, 4);
    private static final UUID MESSAGE = new UUID(0, 5);
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");

    @Mock private KafkaTemplate<String, Object> kafka;
    @InjectMocks private ChatEventPublisher publisher;

    private Message message;

    @BeforeEach
    void setUp() {
        message = Message.builder().id(MESSAGE).conversationId(CONVERSATION)
                .senderId(SENDER).createdAt(CREATED_AT).build();
    }

    @Test
    void publishesOnePayloadPerRecipientWithStableRetryIdAndIndividualMute() {
        when(kafka.send(eq("chat.messages"), eq(CONVERSATION.toString()), anyMap()))
                .thenReturn(CompletableFuture.completedFuture(null));
        List<ConversationMember> members = List.of(member(SENDER, false), member(null, false),
                member(PARTNER, false), member(OTHER, true));

        publisher.publishMessageCreated(message, SENDER, members);
        publisher.publishMessageCreated(message, SENDER, members);

        var payloads = sentPayloads(4);
        assertThat(payloads.get(0)).containsEntry("senderId", SENDER.toString())
                .containsEntry("receiverId", PARTNER.toString())
                .containsEntry("conversationId", CONVERSATION.toString())
                .containsEntry("messageId", MESSAGE.toString())
                .containsEntry("muted", false)
                .containsEntry("createdAt", CREATED_AT.toString());
        assertThat(payloads.get(1)).containsEntry("receiverId", OTHER.toString()).containsEntry("muted", true);
        assertThat(payloads.get(0).get("eventId")).isInstanceOf(String.class)
                .isNotEqualTo(payloads.get(1).get("eventId"));
        assertThat(payloads.get(2)).isEqualTo(payloads.get(0));
        assertThat(payloads.get(3)).isEqualTo(payloads.get(1));
    }

    @Test
    void skipsEventsWithoutMessageOrMembers() {
        publisher.publishMessageCreated(null, SENDER, List.of(member(PARTNER, false)));
        publisher.publishMessageCreated(message, SENDER, null);
        publisher.publishMessageCreated(message, SENDER, List.of());

        verifyNoInteractions(kafka);
    }

    @Test
    void continuesPublishingAfterSynchronousAndAsynchronousKafkaFailures() {
        message.setCreatedAt(null);
        var failed = CompletableFuture.<SendResult<String, Object>>failedFuture(
                new IllegalStateException("async failed"));
        when(kafka.send(eq("chat.messages"), eq(CONVERSATION.toString()), anyMap()))
                .thenThrow(new IllegalStateException("sync failed"))
                .thenReturn(failed);

        assertThatCode(() -> publisher.publishMessageCreated(message, SENDER,
                List.of(member(PARTNER, false), member(OTHER, false)))).doesNotThrowAnyException();

        var payloads = sentPayloads(2);
        assertThat(payloads.get(0)).containsEntry("receiverId", PARTNER.toString());
        assertThat(payloads.get(1)).containsEntry("receiverId", OTHER.toString());
        assertThatCode(() -> Instant.parse((String) payloads.get(1).get("createdAt"))).doesNotThrowAnyException();
    }

    private List<Map<String, Object>> sentPayloads(int count) {
        ArgumentCaptor<Map<String, Object>> payloads = ArgumentCaptor.captor();
        verify(kafka, times(count)).send(eq("chat.messages"), eq(CONVERSATION.toString()), payloads.capture());
        return payloads.getAllValues();
    }

    private ConversationMember member(UUID userId, boolean muted) {
        return ConversationMember.builder().userId(userId).conversationId(CONVERSATION).muted(muted).build();
    }
}
