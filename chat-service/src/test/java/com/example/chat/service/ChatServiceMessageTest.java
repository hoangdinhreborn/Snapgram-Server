package com.example.chat.service;

import com.example.chat.client.AuthServiceClient;
import com.example.chat.dto.message.MessageResponse;
import com.example.chat.dto.message.SendMessageRequest;
import com.example.chat.entity.Conversation;
import com.example.chat.entity.ConversationMember;
import com.example.chat.entity.Message;
import com.example.chat.exception.NotFoundException;
import com.example.chat.messaging.ChatEventPublisher;
import com.example.chat.repository.ConversationMemberRepository;
import com.example.chat.repository.ConversationReadStatusRepository;
import com.example.chat.repository.ConversationRepository;
import com.example.chat.repository.MessageRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatServiceMessageTest {

    private static final UUID ME = new UUID(0, 1);
    private static final UUID PARTNER = new UUID(0, 2);
    private static final UUID CONVERSATION = new UUID(0, 3);
    private static final UUID MESSAGE = new UUID(0, 4);
    private static final UUID OLDER = new UUID(0, 5);
    private static final UUID CURSOR = new UUID(0, 6);
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");

    @Mock private ConversationRepository conversations;
    @Mock private ConversationMemberRepository members;
    @Mock private MessageRepository messages;
    @Mock private ConversationReadStatusRepository readStatuses;
    @Mock private AuthServiceClient auth;
    @Mock private ChatEventPublisher events;
    @Mock private ChatRealtimeService realtime;
    @InjectMocks private ChatService service;

    @Test
    void sendsMediaWithoutTextAndPublishesOnlyAfterPersistence() {
        requireMember();
        var conversation = Conversation.builder().id(CONVERSATION).type("DIRECT").updatedAt(CREATED_AT).build();
        var active = List.of(member(ME), member(PARTNER));
        when(conversations.findById(CONVERSATION)).thenReturn(Optional.of(conversation));
        when(members.findByConversationIdAndLeftAtIsNull(CONVERSATION)).thenReturn(active);
        when(messages.save(any(Message.class))).thenAnswer(call -> {
            Message saved = call.getArgument(0);
            saved.setId(MESSAGE);
            saved.setCreatedAt(CREATED_AT);
            return saved;
        });
        var request = SendMessageRequest.builder().type("IMAGE").mediaUrl("/media/photo.png").build();

        MessageResponse response = service.sendMessage(CONVERSATION, ME, request);

        var saved = ArgumentCaptor.forClass(Message.class);
        var order = inOrder(auth, messages, conversations, realtime, events);
        order.verify(auth).isMutuallyBlocked(ME, PARTNER);
        order.verify(messages).save(saved.capture());
        order.verify(conversations).save(conversation);
        order.verify(realtime).broadcastMessage(response);
        order.verify(events).publishMessageCreated(saved.getValue(), ME, active);
        assertThat(saved.getValue().getConversationId()).isEqualTo(CONVERSATION);
        assertThat(saved.getValue().getSenderId()).isEqualTo(ME);
        assertThat(saved.getValue().getContent()).isNull();
        assertThat(response.getId()).isEqualTo(MESSAGE.toString());
        assertThat(response.getType()).isEqualTo("IMAGE");
        assertThat(response.getMediaUrl()).isEqualTo("/media/photo.png");
        assertThat(response.getContent()).isNull();
        assertThat(conversation.getUpdatedAt()).isNotEqualTo(CREATED_AT);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void rejectsMissingTextWithNoUsableMedia(String mediaUrl) {
        requireMember();
        var request = SendMessageRequest.builder().mediaUrl(mediaUrl).build();

        assertThatThrownBy(() -> service.sendMessage(CONVERSATION, ME, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Nội dung tin nhắn không được để trống");

        verifyNoInteractions(conversations, messages, auth, realtime, events);
    }

    @Test
    void reportsMissingConversationBeforePersistingMessage() {
        requireMember();
        when(conversations.findById(CONVERSATION)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sendMessage(CONVERSATION, ME,
                SendMessageRequest.builder().content("Hello").build()))
                .isInstanceOf(NotFoundException.class).hasMessage("Không tìm thấy hội thoại");

        verifyNoInteractions(messages, auth, realtime, events);
    }

    @Test
    void doesNotBroadcastWhenMessagePersistenceFails() {
        requireMember();
        when(conversations.findById(CONVERSATION)).thenReturn(Optional.of(Conversation.builder().id(CONVERSATION).build()));
        var failure = new IllegalStateException("database unavailable");
        when(messages.save(any(Message.class))).thenThrow(failure);

        assertThatThrownBy(() -> service.sendMessage(CONVERSATION, ME,
                SendMessageRequest.builder().content("Hello").build())).isSameAs(failure);

        verifyNoInteractions(events, realtime);
    }

    @Test
    void deletesOwnMessageBeforeBroadcastingDeletion() {
        requireMember();
        Message message = message(MESSAGE, CREATED_AT, ME);
        when(messages.findByIdAndConversationId(MESSAGE, CONVERSATION)).thenReturn(Optional.of(message));

        service.deleteMessage(CONVERSATION, MESSAGE, ME);

        var order = inOrder(messages, realtime);
        order.verify(messages).save(message);
        order.verify(realtime).broadcastMessageDeleted(CONVERSATION, MESSAGE);
        assertThat(message.isDeleted()).isTrue();
        assertThat(message.getEditedAt()).isNotNull();
        verifyNoInteractions(events);
    }

    @Test
    void rejectsDeletingMessageOutsideConversation() {
        requireMember();
        when(messages.findByIdAndConversationId(MESSAGE, CONVERSATION)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteMessage(CONVERSATION, MESSAGE, ME))
                .isInstanceOf(NotFoundException.class).hasMessage("Không tìm thấy tin nhắn");

        verifyNoInteractions(realtime, events);
    }

    @Test
    void cursorLoadsOlderMessagesAndUsesOldestResultAsNextCursor() {
        requireMember();
        var page = PageRequest.of(0, 2);
        var cursor = message(CURSOR, CREATED_AT.plusSeconds(10), PARTNER);
        when(messages.findById(CURSOR)).thenReturn(Optional.of(cursor));
        when(messages.findByConversationIdAndIsDeletedFalseAndCreatedAtBeforeOrderByCreatedAtDesc(
                CONVERSATION, cursor.getCreatedAt(), page))
                .thenReturn(new PageImpl<>(List.of(
                        message(MESSAGE, CREATED_AT, ME), message(OLDER, CREATED_AT.minusSeconds(10), PARTNER)), page, 3));

        var response = service.getConversationMessages(CONVERSATION, ME, CURSOR.toString(), 0, 2);

        assertThat(response.getContent()).extracting(MessageResponse::getId)
                .containsExactly(OLDER.toString(), MESSAGE.toString());
        assertThat(response.isHasMore()).isTrue();
        assertThat(response.getNextCursor()).isEqualTo(OLDER.toString());
        assertThat(response.getTotalElements()).isEqualTo(3);
    }

    @ParameterizedTest
    @CsvSource({"-1, 0, 0, 1", "4, 100, 4, 50"})
    void blankCursorUsesClampedPageAndReturnsAnEmptyResult(int page, int size, int safePage, int safeSize) {
        requireMember();
        var expected = PageRequest.of(safePage, safeSize);
        when(messages.findByConversationIdAndIsDeletedFalseOrderByCreatedAtDesc(CONVERSATION, expected))
                .thenReturn(Page.empty(expected));

        var response = service.getConversationMessages(CONVERSATION, ME, "   ", page, size);

        assertThat(response.getContent()).isEmpty();
        assertThat(response.isHasMore()).isFalse();
        assertThat(response.getNextCursor()).isNull();
        assertThat(response.getTotalElements()).isZero();
    }

    @Test
    void missingCursorFallsBackToUnboundedQueryForRequestedPage() {
        requireMember();
        var page = PageRequest.of(1, 2);
        when(messages.findById(CURSOR)).thenReturn(Optional.empty());
        when(messages.findByConversationIdAndIsDeletedFalseOrderByCreatedAtDesc(CONVERSATION, page))
                .thenReturn(new PageImpl<>(List.of(message(OLDER, CREATED_AT, PARTNER)), page, 3));

        var response = service.getConversationMessages(CONVERSATION, ME, CURSOR.toString(), 1, 2);

        assertThat(response.getContent()).extracting(MessageResponse::getId).containsExactly(OLDER.toString());
        assertThat(response.isHasMore()).isFalse();
        assertThat(response.getNextCursor()).isNull();
        assertThat(response.getTotalElements()).isEqualTo(3);
    }

    @Test
    void rejectsMalformedCursorBeforeQueryingMessages() {
        requireMember();

        assertThatThrownBy(() -> service.getConversationMessages(CONVERSATION, ME, "not-a-uuid", 0, 20))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Giá trị UUID không hợp lệ: not-a-uuid");

        verifyNoInteractions(messages);
    }

    @Test
    void doesNotInventCursorWhenEmptyPageStillReportsMoreResults() {
        requireMember();
        var page = PageRequest.of(0, 2);
        when(messages.findByConversationIdAndIsDeletedFalseOrderByCreatedAtDesc(CONVERSATION, page))
                .thenReturn(new PageImpl<>(List.of(), page, 3));

        var response = service.getConversationMessages(CONVERSATION, ME, null, 0, 2);

        assertThat(response.getContent()).isEmpty();
        assertThat(response.isHasMore()).isTrue();
        assertThat(response.getTotalElements()).isEqualTo(3L);
        assertThat(response.getNextCursor()).isNull();
    }

    private void requireMember() {
        when(members.existsByConversationIdAndUserIdAndLeftAtIsNull(CONVERSATION, ME)).thenReturn(true);
    }

    private ConversationMember member(UUID id) {
        return ConversationMember.builder().conversationId(CONVERSATION).userId(id).build();
    }

    private Message message(UUID id, Instant time, UUID sender) {
        return Message.builder().id(id).conversationId(CONVERSATION).senderId(sender).createdAt(time).build();
    }
}
