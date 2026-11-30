package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.client.AuthServiceClient.UserSummary;
import com.example.content.dto.comment.CreateCommentRequest;
import com.example.content.entity.Comment;
import com.example.content.entity.Post;
import com.example.content.entity.PostStatus;
import com.example.content.entity.UserPrivacyView;
import com.example.content.entity.Visibility;
import com.example.content.event.ContentInteractionEvent;
import com.example.content.event.EventIds;
import com.example.content.event.MentionEvent;
import com.example.content.repository.CloseFriendRepository;
import com.example.content.repository.CommentLikeRepository;
import com.example.content.repository.CommentRepository;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.PostRepository;
import com.example.content.repository.UserPrivacyViewRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CommentServiceMentionTest {
    @Mock CommentRepository comments;
    @Mock CommentLikeRepository likes;
    @Mock PostRepository posts;
    @Mock AuthServiceClient auth;
    @Mock UserPrivacyViewRepository privacy;
    @Mock FollowRepository follows;
    @Mock CloseFriendRepository friends;
    @Mock KafkaTemplate<String, Object> kafka;

    private final UUID owner = UUID.randomUUID();
    private final UUID commenter = UUID.randomUUID();
    private final UUID parentAuthor = UUID.randomUUID();
    private final UUID postId = UUID.randomUUID();
    private final UUID commentId = UUID.randomUUID();
    private final UUID parentId = UUID.randomUUID();
    private final Instant createdAt = Instant.now();
    private CommentService service;

    @BeforeEach
    void setUp() {
        PrivacyAccessService privacyAccess = new PrivacyAccessService(privacy, follows, friends, auth);
        service = new CommentService(comments, likes, posts, auth, new MentionService(auth, privacy, follows, friends),
                new NotificationEventPublisher(kafka), privacyAccess);
        Post post = new Post();
        post.setId(postId);
        post.setAuthorId(owner);
        post.setVisibility(Visibility.PUBLIC);
        when(posts.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post));
        when(comments.save(any(Comment.class))).thenAnswer(invocation -> {
            Comment saved = invocation.getArgument(0);
            saved.setId(commentId);
            saved.setCreatedAt(createdAt);
            return saved;
        });
    }

    @Test
    void replyMentionsWinOverBothOrdinaryEventsAndPublishOnlyAfterCommit() {
        stubParent();
        when(privacy.findById(owner)).thenReturn(Optional.of(new UserPrivacyView()));
        when(auth.resolveMentions(commenter, List.of("Owner", "Parent"), List.of())).thenReturn(Optional.of(List.of(
                summary(owner, "Owner"), summary(parentAuthor, "Parent"))));
        when(auth.resolveMentions(owner, List.of(), List.of(parentAuthor)))
                .thenReturn(Optional.of(List.of(summary(parentAuthor, "Parent"))));
        when(kafka.send(eq("mention.events"), anyString(), any(MentionEvent.class)))
                .thenReturn(CompletableFuture.completedFuture(null));

        transaction().executeWithoutResult(status -> {
            service.createComment(postId, commenter, request("@Owner @Parent @Parent", parentId));
            verifyNoInteractions(kafka);
        });

        ArgumentCaptor<MentionEvent> events = ArgumentCaptor.forClass(MentionEvent.class);
        verify(kafka, times(2)).send(eq("mention.events"), anyString(), events.capture());
        assertThat(events.getAllValues()).extracting(MentionEvent::getMentionedUserId)
                .containsExactly(owner.toString(), parentAuthor.toString());
        assertThat(events.getAllValues()).allSatisfy(event -> {
            assertThat(event.getCommentId()).isEqualTo(commentId.toString());
            assertThat(event.getPostId()).isEqualTo(postId.toString());
            assertThat(event.getAuthorId()).isEqualTo(commenter.toString());
            assertThat(event.getEventId()).isEqualTo(EventIds.stableFor("mention.events", postId.toString(),
                    commentId.toString(), event.getMentionedUserId()));
        });
        verify(kafka, never()).send(eq("content.interaction"), anyString(), any());
    }

    @Test
    void authFailureFallsBackToOrdinaryCommentAndReplyNotifications() {
        stubParent();
        when(privacy.findById(owner)).thenReturn(Optional.of(new UserPrivacyView()));
        when(auth.resolveMentions(commenter, List.of("Parent"), List.of())).thenReturn(Optional.empty());
        when(kafka.send(eq("content.interaction"), eq(postId.toString()), any(ContentInteractionEvent.class)))
                .thenReturn(CompletableFuture.completedFuture(null));

        service.createComment(postId, commenter, request("Hello @Parent", parentId));

        ArgumentCaptor<ContentInteractionEvent> events = ArgumentCaptor.forClass(ContentInteractionEvent.class);
        verify(kafka, times(2)).send(eq("content.interaction"), eq(postId.toString()), events.capture());
        assertThat(events.getAllValues()).extracting(ContentInteractionEvent::getType).containsExactly("COMMENT", "REPLY");
        assertThat(events.getAllValues()).extracting(ContentInteractionEvent::getTargetUserId)
                .containsExactly(owner.toString(), parentAuthor.toString());
        verify(kafka, never()).send(eq("mention.events"), anyString(), any());
    }

    @Test
    void rollbackSendsNeitherMentionNorOrdinaryEvent() {
        when(privacy.findById(owner)).thenReturn(Optional.of(new UserPrivacyView()));
        when(auth.resolveMentions(commenter, List.of("Owner"), List.of()))
                .thenReturn(Optional.of(List.of(summary(owner, "Owner"))));

        transaction().executeWithoutResult(status -> {
            service.createComment(postId, commenter, request("@Owner", null));
            status.setRollbackOnly();
        });

        verifyNoInteractions(kafka);
    }

    private void stubParent() {
        Comment parent = new Comment();
        parent.setId(parentId);
        parent.setAuthorId(parentAuthor);
        when(comments.findByIdAndPost_Id(parentId, postId)).thenReturn(Optional.of(parent));
    }

    private static CreateCommentRequest request(String content, UUID parentId) {
        CreateCommentRequest request = new CreateCommentRequest();
        request.setContent(content);
        request.setParentCommentId(parentId);
        return request;
    }

    private static UserSummary summary(UUID id, String username) {
        return UserSummary.builder().id(id.toString()).username(username).build();
    }

    private static TransactionTemplate transaction() {
        return new TransactionTemplate(new AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
            @Override protected void doCommit(DefaultTransactionStatus status) {}
            @Override protected void doRollback(DefaultTransactionStatus status) {}
        });
    }
}
