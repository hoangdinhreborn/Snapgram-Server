package com.example.chat.service;

import com.example.chat.client.AuthServiceClient;
import com.example.chat.dto.conversation.ConversationResponse;
import com.example.chat.entity.Conversation;
import com.example.chat.entity.ConversationMember;
import com.example.chat.entity.ConversationReadStatus;
import com.example.chat.entity.ConversationReadStatus.ReadStatusId;
import com.example.chat.entity.Message;
import com.example.chat.exception.AccessDeniedException;
import com.example.chat.messaging.ChatEventPublisher;
import com.example.chat.repository.ConversationMemberRepository;
import com.example.chat.repository.ConversationReadStatusRepository;
import com.example.chat.repository.ConversationRepository;
import com.example.chat.repository.MessageRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatServiceConversationTest {

    private static final UUID VIEWER = new UUID(0, 1);
    private static final UUID PARTNER = new UUID(0, 2);
    private static final UUID DIRECT = new UUID(0, 3);
    private static final UUID GROUP = new UUID(0, 4);
    private static final UUID CURSOR = new UUID(0, 5);
    private static final UUID SOLO_DIRECT = new UUID(0, 6);
    private static final Instant READ_AT = Instant.parse("2026-01-01T00:00:00Z");

    @Mock private ConversationRepository conversations;
    @Mock private ConversationMemberRepository members;
    @Mock private MessageRepository messages;
    @Mock private ConversationReadStatusRepository readStatuses;
    @Mock private AuthServiceClient auth;
    @Mock private ChatEventPublisher events;
    @Mock private ChatRealtimeService realtime;
    @InjectMocks private ChatService service;

    @Test
    void rejectsMissingTargetBeforeAnyLookupOrWrite() {
        assertThatThrownBy(() -> service.getOrCreateDirectConversation(VIEWER, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("targetUserId là bắt buộc");

        verifyNoInteractions(conversations, members, messages, readStatuses, auth, events, realtime);
    }

    @Test
    void createsDirectConversationAndPersistsAdminAndMemberBeforeEnrichment() {
        when(conversations.save(any(Conversation.class))).thenAnswer(call -> {
            Conversation created = call.getArgument(0);
            created.setId(DIRECT);
            return created;
        });
        when(members.findByConversationIdAndLeftAtIsNull(DIRECT)).thenReturn(List.of(
                member(DIRECT, VIEWER, false), member(DIRECT, PARTNER, false)));
        when(auth.getUsersSummaryMap(List.of(PARTNER))).thenReturn(Map.of());

        ConversationResponse response = service.getOrCreateDirectConversation(VIEWER, PARTNER);

        var created = ArgumentCaptor.forClass(Conversation.class);
        var savedMembers = ArgumentCaptor.forClass(ConversationMember.class);
        var order = inOrder(conversations, members);
        order.verify(conversations).findDirectConversation(VIEWER, PARTNER);
        order.verify(conversations).save(created.capture());
        order.verify(members, times(2)).save(savedMembers.capture());
        order.verify(members).findByConversationIdAndLeftAtIsNull(DIRECT);
        assertThat(created.getValue().getCreatedBy()).isEqualTo(VIEWER);
        assertThat(created.getValue().getType()).isEqualTo("DIRECT");
        assertThat(savedMembers.getAllValues()).extracting(ConversationMember::getConversationId)
                .containsExactly(DIRECT, DIRECT);
        assertThat(savedMembers.getAllValues()).extracting(ConversationMember::getUserId)
                .containsExactly(VIEWER, PARTNER);
        assertThat(savedMembers.getAllValues()).extracting(ConversationMember::getRole)
                .containsExactly("ADMIN", "MEMBER");
        assertThat(response.getId()).isEqualTo(DIRECT.toString());
        assertThat(response.getMemberIds()).containsExactly(VIEWER.toString(), PARTNER.toString());
        assertThat(response.getPartner().getId()).isEqualTo(PARTNER.toString());
        verifyNoInteractions(events, realtime);
    }

    @Test
    void skipsEnrichmentWhenUserHasNoConversations() {
        assertThat(service.getMyConversations(VIEWER)).isEmpty();

        verify(conversations).findActiveByUserId(VIEWER);
        verifyNoInteractions(members, messages, readStatuses, auth);
    }

    @Test
    void batchesUniquePartnersAndPreservesRepositoryOrderWithPerConversationUnreadAndMute() {
        var direct = conversation(DIRECT, "DIRECT");
        var group = conversation(GROUP, "GROUP");
        var soloDirect = conversation(SOLO_DIRECT, "DIRECT");
        when(conversations.findActiveByUserId(VIEWER)).thenReturn(List.of(group, direct, soloDirect));
        when(members.findByConversationIdAndLeftAtIsNull(DIRECT))
                .thenReturn(List.of(member(DIRECT, VIEWER, true), member(DIRECT, PARTNER, false)));
        when(members.findByConversationIdAndLeftAtIsNull(GROUP))
                .thenReturn(List.of(member(GROUP, VIEWER, false), member(GROUP, PARTNER, false)));
        when(members.findByConversationIdAndLeftAtIsNull(SOLO_DIRECT))
                .thenReturn(List.of(member(SOLO_DIRECT, VIEWER, false)));
        when(readStatuses.findByIdUserIdAndIdConversationIdIn(VIEWER, List.of(GROUP, DIRECT, SOLO_DIRECT)))
                .thenReturn(List.of(new ConversationReadStatus(new ReadStatusId(DIRECT, VIEWER), CURSOR, READ_AT)));
        var cursor = Message.builder().id(CURSOR).conversationId(DIRECT).senderId(PARTNER)
                .createdAt(READ_AT).content("Last message").build();
        when(messages.findById(CURSOR)).thenReturn(Optional.of(cursor));
        when(messages.findFirstByConversationIdAndIsDeletedFalseOrderByCreatedAtDesc(DIRECT))
                .thenReturn(Optional.of(cursor));
        when(messages.findFirstByConversationIdAndIsDeletedFalseOrderByCreatedAtDesc(GROUP))
                .thenReturn(Optional.empty());
        when(messages.findFirstByConversationIdAndIsDeletedFalseOrderByCreatedAtDesc(SOLO_DIRECT))
                .thenReturn(Optional.empty());
        when(messages.countUnreadAfter(DIRECT, VIEWER, READ_AT)).thenReturn(2L);
        when(messages.countUnreadAll(GROUP, VIEWER)).thenReturn(4L);
        when(messages.countUnreadAll(SOLO_DIRECT, VIEWER)).thenReturn(0L);
        var profile = new AuthServiceClient.UserSummary();
        profile.setUsername("partner");
        when(auth.getUsersSummaryMap(List.of(PARTNER))).thenReturn(Map.of(PARTNER, profile));

        var response = service.getMyConversations(VIEWER);

        assertThat(response).extracting(ConversationResponse::getId)
                .containsExactly(GROUP.toString(), DIRECT.toString(), SOLO_DIRECT.toString());
        assertThat(response).extracting(ConversationResponse::getUnreadCount).containsExactly(4L, 2L, 0L);
        assertThat(response).extracting(ConversationResponse::isMuted).containsExactly(false, true, false);
        assertThat(response.get(0).getPartner()).isNull();
        assertThat(response.get(1).getPartner().getUsername()).isEqualTo("partner");
        assertThat(response.get(1).getLastReadMessageId()).isEqualTo(CURSOR.toString());
        assertThat(response.get(1).getLastMessage().getContent()).isEqualTo("Last message");
        assertThat(response.get(2).getPartner()).isNull();
        verify(auth).getUsersSummaryMap(List.of(PARTNER));
    }

    @Test
    void requiresAnAuthenticatedViewerBeforeLoadingMembersOrMessages() {
        when(conversations.findById(DIRECT)).thenReturn(Optional.of(conversation(DIRECT, "DIRECT")));

        assertThatThrownBy(() -> service.getConversation(DIRECT, null))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Bạn cần đăng nhập để sử dụng chat");

        verifyNoInteractions(members, messages, readStatuses, auth, events, realtime);
    }

    @Test
    void returnsMutedConversationAndCountsAllUnreadWhenReadCursorIsMissing() {
        when(conversations.findById(DIRECT)).thenReturn(Optional.of(conversation(DIRECT, "DIRECT")));
        when(members.existsByConversationIdAndUserIdAndLeftAtIsNull(DIRECT, VIEWER)).thenReturn(true);
        when(members.findByConversationIdAndLeftAtIsNull(DIRECT)).thenReturn(List.of(
                member(DIRECT, VIEWER, true), member(DIRECT, PARTNER, false)));
        when(auth.getUsersSummaryMap(List.of(PARTNER))).thenReturn(Map.of());
        var statusId = new ReadStatusId(DIRECT, VIEWER);
        when(readStatuses.findById(statusId))
                .thenReturn(Optional.of(new ConversationReadStatus(statusId, CURSOR, READ_AT)));
        when(messages.findById(CURSOR)).thenReturn(Optional.empty());
        when(messages.countUnreadAll(DIRECT, VIEWER)).thenReturn(3L);

        ConversationResponse response = service.getConversation(DIRECT, VIEWER);

        assertThat(response.isMuted()).isTrue();
        assertThat(response.getUnreadCount()).isEqualTo(3L);
        assertThat(response.getLastReadMessageId()).isEqualTo(CURSOR.toString());
        assertThat(response.getPartner().getUsername()).isNull();
    }

    private Conversation conversation(UUID id, String type) {
        return Conversation.builder().id(id).type(type).createdBy(VIEWER).createdAt(READ_AT).build();
    }

    private ConversationMember member(UUID conversationId, UUID userId, boolean muted) {
        return ConversationMember.builder().conversationId(conversationId).userId(userId).muted(muted).build();
    }
}
