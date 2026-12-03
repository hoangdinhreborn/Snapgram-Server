package com.example.chat.service;

import com.example.chat.client.AuthServiceClient;
import com.example.chat.entity.Conversation;
import com.example.chat.entity.ConversationMember;
import com.example.chat.entity.ConversationReadStatus;
import com.example.chat.entity.ConversationReadStatus.ReadStatusId;
import com.example.chat.entity.Message;
import com.example.chat.exception.NotFoundException;
import com.example.chat.messaging.ChatEventPublisher;
import com.example.chat.repository.ConversationMemberRepository;
import com.example.chat.repository.ConversationReadStatusRepository;
import com.example.chat.repository.ConversationRepository;
import com.example.chat.repository.MessageRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatServiceReadStateTest {

    private static final UUID ME = new UUID(0, 1);
    private static final UUID PARTNER = new UUID(0, 2);
    private static final UUID CONVERSATION = new UUID(0, 3);
    private static final UUID SECOND = new UUID(0, 4);
    private static final UUID THIRD = new UUID(0, 5);
    private static final UUID OLD = new UUID(0, 6);
    private static final UUID NEW = new UUID(0, 7);
    private static final Instant OLD_TIME = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant NEW_TIME = OLD_TIME.plusSeconds(10);

    @Mock private ConversationRepository conversations;
    @Mock private ConversationMemberRepository members;
    @Mock private MessageRepository messages;
    @Mock private ConversationReadStatusRepository readStatuses;
    @Mock private AuthServiceClient auth;
    @Mock private ChatEventPublisher events;
    @Mock private ChatRealtimeService realtime;
    @InjectMocks private ChatService service;

    @Test
    void advancesExistingReadCursorToLatestMessageAndPublishesMatchingReceipt() {
        stubConversationDetails();
        var latest = Message.builder().id(NEW).conversationId(CONVERSATION).senderId(PARTNER)
                .createdAt(NEW_TIME).build();
        var id = new ReadStatusId(CONVERSATION, ME);
        var stored = new ConversationReadStatus(id, OLD, OLD_TIME);
        when(readStatuses.findById(id)).thenReturn(Optional.of(stored));
        when(messages.findFirstByConversationIdAndIsDeletedFalseOrderByCreatedAtDesc(CONVERSATION))
                .thenReturn(Optional.of(latest));
        when(messages.findById(NEW)).thenReturn(Optional.of(latest));

        var response = service.markRead(CONVERSATION, ME, null);

        assertThat(stored.getId()).isEqualTo(id);
        assertThat(stored.getLastReadMessageId()).isEqualTo(NEW);
        assertThat(stored.getUpdatedAt()).isNotEqualTo(OLD_TIME);
        assertThat(response.getLastReadMessageId()).isEqualTo(NEW.toString());
        assertThat(response.getUnreadCount()).isZero();
        var order = inOrder(readStatuses, realtime);
        order.verify(readStatuses).save(stored);
        order.verify(realtime).broadcastReadReceipt(CONVERSATION, ME, NEW, stored.getUpdatedAt());
        verify(messages).countUnreadAfter(CONVERSATION, ME, NEW_TIME);
        verifyNoInteractions(events);
    }

    @Test
    void returnsEmptyConversationWithoutPersistingReadReceipt() {
        stubConversationDetails();

        var response = service.markRead(CONVERSATION, ME, null);

        assertThat(response.getId()).isEqualTo(CONVERSATION.toString());
        assertThat(response.getLastReadMessageId()).isNull();
        assertThat(response.getLastMessage()).isNull();
        assertThat(response.getUnreadCount()).isZero();
        verify(readStatuses, never()).save(any());
        verifyNoInteractions(realtime, events);
    }

    @Test
    void rejectsReadCursorFromAnotherConversation() {
        requireMember();
        when(messages.findByIdAndConversationId(NEW, CONVERSATION)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.markRead(CONVERSATION, ME, NEW))
                .isInstanceOf(NotFoundException.class).hasMessage("Tin nhắn không thuộc hội thoại này");

        verifyNoInteractions(readStatuses, conversations, auth, realtime, events);
    }

    @Test
    void totalUnreadUsesCursorOnlyWhenItsMessageExists() {
        List<UUID> ids = List.of(CONVERSATION, SECOND, THIRD);
        when(conversations.findActiveByUserId(ME)).thenReturn(ids.stream()
                .map(id -> Conversation.builder().id(id).build()).toList());
        var status = new ConversationReadStatus(new ReadStatusId(CONVERSATION, ME), NEW, NEW_TIME);
        var stale = new ConversationReadStatus(new ReadStatusId(SECOND, ME), OLD, OLD_TIME);
        when(readStatuses.findByIdUserIdAndIdConversationIdIn(ME, ids)).thenReturn(List.of(status, stale));
        when(messages.findById(NEW)).thenReturn(Optional.of(Message.builder().createdAt(NEW_TIME).build()));
        when(messages.findById(OLD)).thenReturn(Optional.empty());
        when(messages.countUnreadAfter(CONVERSATION, ME, NEW_TIME)).thenReturn(2L);
        when(messages.countUnreadAll(SECOND, ME)).thenReturn(4L);
        when(messages.countUnreadAll(THIRD, ME)).thenReturn(1L);

        assertThat(service.getTotalUnread(ME)).isEqualTo(7);

        verifyNoInteractions(members, auth, realtime, events);
    }

    @Test
    void totalUnreadIsZeroWithoutActiveConversations() {
        assertThat(service.getTotalUnread(ME)).isZero();

        verifyNoInteractions(messages, readStatuses, auth, realtime);
    }

    @Test
    void typingChecksOtherActiveMemberThenBroadcasts() {
        stubTypingMembers();

        service.sendTyping(CONVERSATION, ME, "viewer", true);

        var order = inOrder(auth, realtime);
        order.verify(auth).isMutuallyBlocked(ME, PARTNER);
        order.verify(realtime).broadcastTyping(CONVERSATION, ME, "viewer", true);
        verify(auth, never()).isMutuallyBlocked(ME, ME);
        verifyNoInteractions(messages, readStatuses, events);
    }

    @Test
    void suppressesTypingIfAnotherMemberIsBlocked() {
        stubTypingMembers();
        when(auth.isMutuallyBlocked(ME, PARTNER)).thenReturn(true);

        service.sendTyping(CONVERSATION, ME, "viewer", false);

        verifyNoInteractions(realtime, events);
    }

    private void requireMember() {
        when(members.existsByConversationIdAndUserIdAndLeftAtIsNull(CONVERSATION, ME)).thenReturn(true);
    }

    private void stubConversationDetails() {
        requireMember();
        when(conversations.findById(CONVERSATION)).thenReturn(Optional.of(
                Conversation.builder().id(CONVERSATION).type("DIRECT").build()));
        when(members.findByConversationIdAndLeftAtIsNull(CONVERSATION)).thenReturn(List.of(member(ME), member(PARTNER)));
        when(auth.getUsersSummaryMap(List.of(PARTNER))).thenReturn(Map.of());
    }

    private void stubTypingMembers() {
        requireMember();
        when(members.findByConversationIdAndLeftAtIsNull(CONVERSATION)).thenReturn(List.of(member(ME), member(PARTNER)));
    }

    private ConversationMember member(UUID id) {
        return ConversationMember.builder().conversationId(CONVERSATION).userId(id).build();
    }
}
