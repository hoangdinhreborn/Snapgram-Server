package com.example.chat.service;

import com.example.chat.dto.message.MessageResponse;
import com.example.chat.entity.ConversationMember;
import com.example.chat.repository.ConversationMemberRepository;
import com.example.chat.websocket.ChatSessionRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatRealtimeServiceTest {

    private static final UUID CONVERSATION = new UUID(0, 10);
    private static final UUID SENDER = new UUID(0, 11);
    private static final UUID PARTNER = new UUID(0, 12);
    private static final UUID MESSAGE = new UUID(0, 13);
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");

    @Mock private ConversationMemberRepository members;
    @Mock private ChatSessionRegistry sessions;

    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void createdEventIncludesMessageAndReachesSenderAndPartner() throws Exception {
        stubActiveMembers(List.of(SENDER, PARTNER));
        var message = MessageResponse.builder()
                .id(MESSAGE.toString()).conversationId(CONVERSATION.toString())
                .senderId(SENDER.toString()).type("TEXT").content("Hello").createdAt(CREATED_AT).build();

        service().broadcastMessage(message);

        JsonNode data = eventFor(List.of(SENDER, PARTNER), "MESSAGE_CREATED");
        assertThat(data.path("conversationId").asText()).isEqualTo(CONVERSATION.toString());
        assertThat(data.path("message").path("createdAt").asText()).isEqualTo(CREATED_AT.toString());
        assertThat(json.treeToValue(data.path("message"), MessageResponse.class)).isEqualTo(message);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "not-a-uuid")
    void ignoresMessagesWithoutValidConversationId(String conversationId) {
        service().broadcastMessage(MessageResponse.builder().conversationId(conversationId).build());

        verifyNoInteractions(members, sessions);
    }

    @Test
    void typingOnlyReachesOtherMembersAndIncludesStopSignal() throws Exception {
        stubActiveMembers(List.of(SENDER, PARTNER));

        service().broadcastTyping(CONVERSATION, SENDER, "sender", false);

        JsonNode data = eventFor(List.of(PARTNER), "TYPING");
        assertThat(data.path("conversationId").asText()).isEqualTo(CONVERSATION.toString());
        assertThat(data.path("userId").asText()).isEqualTo(SENDER.toString());
        assertThat(data.path("username").asText()).isEqualTo("sender");
        assertThat(data.get("typing").booleanValue()).isFalse();
    }

    @Test
    void skipsSerializationWhenNoOtherMemberCanReceiveTyping() {
        stubActiveMembers(List.of(SENDER));
        ObjectMapper mapper = mock(ObjectMapper.class);

        new ChatRealtimeService(sessions, members, mapper).broadcastTyping(CONVERSATION, SENDER, "sender", true);

        verifyNoInteractions(mapper, sessions);
    }

    @Test
    void readReceiptIncludesCursorAndExactReadTime() throws Exception {
        stubActiveMembers(List.of(SENDER, PARTNER));

        service().broadcastReadReceipt(CONVERSATION, SENDER, MESSAGE, CREATED_AT);

        JsonNode data = eventFor(List.of(PARTNER), "READ_RECEIPT");
        assertThat(data.path("userId").asText()).isEqualTo(SENDER.toString());
        assertThat(data.path("lastReadMessageId").asText()).isEqualTo(MESSAGE.toString());
        assertThat(data.path("readAt").asText()).isEqualTo(CREATED_AT.toString());
    }

    @Test
    void readReceiptCanCarryNullCursorAndDefaultTime() throws Exception {
        stubActiveMembers(List.of(SENDER, PARTNER));

        service().broadcastReadReceipt(CONVERSATION, SENDER, null, null);

        JsonNode data = eventFor(List.of(PARTNER), "READ_RECEIPT");
        assertThat(data.get("lastReadMessageId").isNull()).isTrue();
        assertThatCode(() -> Instant.parse(data.path("readAt").asText())).doesNotThrowAnyException();
    }

    @Test
    void deletionReachesAllActiveMembersWithMessageId() throws Exception {
        stubActiveMembers(List.of(SENDER, PARTNER));

        service().broadcastMessageDeleted(CONVERSATION, MESSAGE);

        JsonNode data = eventFor(List.of(SENDER, PARTNER), "MESSAGE_DELETED");
        assertThat(data.path("conversationId").asText()).isEqualTo(CONVERSATION.toString());
        assertThat(data.path("messageId").asText()).isEqualTo(MESSAGE.toString());
    }

    @Test
    void serializationFailureDoesNotSendPartialPayload() throws Exception {
        stubActiveMembers(List.of(PARTNER));
        ObjectMapper mapper = mock(ObjectMapper.class);
        when(mapper.writeValueAsString(anyMap())).thenThrow(new IllegalStateException("cannot serialize"));

        assertThatCode(() -> new ChatRealtimeService(sessions, members, mapper)
                .broadcastMessageDeleted(CONVERSATION, MESSAGE)).doesNotThrowAnyException();

        verifyNoInteractions(sessions);
    }

    private ChatRealtimeService service() {
        return new ChatRealtimeService(sessions, members, json);
    }

    private void stubActiveMembers(List<UUID> ids) {
        when(members.findByConversationIdAndLeftAtIsNull(CONVERSATION)).thenReturn(ids.stream()
                .map(id -> ConversationMember.builder().conversationId(CONVERSATION).userId(id).build())
                .toList());
    }

    private JsonNode eventFor(List<UUID> recipients, String type) throws Exception {
        var payload = ArgumentCaptor.forClass(String.class);
        verify(sessions).sendToUsers(eq(recipients), payload.capture());
        JsonNode envelope = json.readTree(payload.getValue());
        assertThat(envelope.path("type").asText()).isEqualTo(type);
        return envelope.path("data");
    }
}
