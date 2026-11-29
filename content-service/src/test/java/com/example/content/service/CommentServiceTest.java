package com.example.content.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import com.example.content.client.AuthServiceClient;
import com.example.content.dto.comment.CreateCommentRequest;
import com.example.content.entity.*;
import com.example.content.event.ContentInteractionEvent;
import com.example.content.exception.*;
import com.example.content.repository.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CommentServiceTest {
    @Mock CommentRepository commentRepository;
    @Mock CommentLikeRepository commentLikeRepository;
    @Mock PostRepository postRepository;
    @Mock AuthServiceClient authServiceClient;
    @Mock KafkaTemplate<String, Object> kafkaTemplate;
    @InjectMocks CommentService service;

    private final UUID authorId = UUID.randomUUID();
    private final UUID postAuthorId = UUID.randomUUID();
    private final UUID postId = UUID.randomUUID();
    private final UUID commentId = UUID.randomUUID();

    @Test
    void rejectsEmptyContentAndBlankMediaBeforePersistingOrPublishing() {
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post()));
        var request = new CreateCommentRequest();
        request.setContent("  ");
        request.setMediaUrl("  ");

        assertThatThrownBy(() -> service.createComment(postId, authorId, request))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(commentRepository, kafkaTemplate);
        verify(postRepository, never()).incrementCommentCount(postId);
    }

    @Test
    void rejectsReplyWhoseParentIsNotInTheSamePost() {
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post()));
        var request = new CreateCommentRequest();
        request.setContent("hello");
        request.setParentCommentId(UUID.randomUUID());

        assertThatThrownBy(() -> service.createComment(postId, authorId, request))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Parent comment not found in this post");
        verify(commentRepository).findByIdAndPost_Id(request.getParentCommentId(), postId);
        verify(commentRepository, never()).save(any());
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void flattensNestedReplyAndNotifiesPostOwnerAndRepliedToAuthor() {
        var parent = comment();
        var rootId = UUID.randomUUID();
        var parentAuthorId = UUID.randomUUID();
        parent.setParentCommentId(rootId);
        parent.setAuthorId(parentAuthorId);
        var request = new CreateCommentRequest();
        request.setParentCommentId(commentId);
        request.setMediaUrl(" https://example.test/animation ");
        request.setMediaType(" gif ");
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post()));
        when(commentRepository.findByIdAndPost_Id(commentId, postId)).thenReturn(Optional.of(parent));
        var replyId = UUID.randomUUID();
        when(commentRepository.save(any())).thenAnswer(invocation -> {
            Comment saved = invocation.getArgument(0);
            saved.setId(replyId);
            return saved;
        });
        when(kafkaTemplate.send(eq("content.interaction"), eq(postId.toString()), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        var response = service.createComment(postId, authorId, request);

        assertThat(response.getParentCommentId()).isEqualTo(rootId.toString());
        assertThat(response.getContent()).isNull();
        assertThat(response.getMediaType()).isEqualTo("GIF");
        assertThat(response.getMediaUrl()).isEqualTo("https://example.test/animation");
        verify(postRepository).incrementCommentCount(postId);
        var events = ArgumentCaptor.forClass(ContentInteractionEvent.class);
        verify(kafkaTemplate, times(2)).send(eq("content.interaction"), eq(postId.toString()), events.capture());
        assertThat(events.getAllValues()).satisfiesExactly(
                event -> {
                    assertThat(event.getType()).isEqualTo("COMMENT");
                    assertThat(event.getTargetUserId()).isEqualTo(postAuthorId.toString());
                    assertThat(event.getEventId()).isEqualTo(replyId.toString());
                },
                event -> {
                    assertThat(event.getType()).isEqualTo("REPLY");
                    assertThat(event.getTargetUserId()).isEqualTo(parentAuthorId.toString());
                    assertThat(event.getEventId()).isNotEqualTo(replyId.toString());
                });
    }

    @Test
    void rootCommentPageMapsViewerLikeAndReplyCount() {
        var requester = UUID.randomUUID();
        var pageable = PageRequest.of(0, 3);
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post()));
        when(commentRepository.findRootCommentsByPostId(postId, pageable))
                .thenReturn(new PageImpl<>(List.of(comment()), pageable, 8));
        when(commentRepository.countRepliesByParentIds(postId, List.of(commentId)))
                .thenReturn(List.<Object[]>of(new Object[]{commentId, 4L}));
        when(commentLikeRepository.existsByIdCommentIdAndIdUserId(commentId, requester)).thenReturn(true);
        when(authServiceClient.getUsersSummaryMap(List.of(authorId))).thenReturn(Map.of());

        var page = service.getRootComments(postId, requester, pageable);

        assertThat(page.getTotalElements()).isEqualTo(8);
        assertThat(page.getContent()).singleElement().satisfies(response -> {
            assertThat(response.getId()).isEqualTo(commentId.toString());
            assertThat(response.isLikedByMe()).isTrue();
            assertThat(response.getReplyCount()).isEqualTo(4L);
        });
    }

    @Test
    void replyPagePreservesParentAndUsesBatchedAuthorSummaries() {
        var pageable = PageRequest.of(0, 4);
        var parentId = UUID.randomUUID();
        var reply = comment();
        reply.setParentCommentId(parentId);
        var author = AuthServiceClient.UserSummary.builder().username("reply-author").verified(true).build();
        when(commentRepository.findReplies(postId, parentId, pageable))
                .thenReturn(new PageImpl<>(List.of(reply), pageable, 6));
        when(authServiceClient.getUsersSummaryMap(List.of(authorId))).thenReturn(Map.of(authorId, author));

        var page = service.getReplies(postId, parentId, postAuthorId, pageable);

        assertThat(page.getTotalElements()).isEqualTo(6);
        assertThat(page.getContent()).singleElement().satisfies(response -> {
            assertThat(response.getParentCommentId()).isEqualTo(parentId.toString());
            assertThat(response.getAuthorUsername()).isEqualTo("reply-author");
            assertThat(response.getAuthorVerified()).isTrue();
            assertThat(response.getReplyCount()).isNull();
        });
    }

    @Test
    void onlyCommentAuthorOrPostOwnerMayDelete() {
        var comment = comment();
        when(commentRepository.findByIdAndPost_Id(commentId, postId)).thenReturn(Optional.of(comment));

        assertThatThrownBy(() -> service.deleteComment(postId, commentId, UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
        verify(commentRepository, never()).delete(any());
        verifyNoInteractions(postRepository);

        service.deleteComment(postId, commentId, postAuthorId);

        verify(commentRepository).delete(comment);
        verify(postRepository).decrementCommentCount(postId);
    }

    @Test
    void likesOnceAndRejectsDuplicateWithoutIncrementingAgain() {
        when(commentRepository.findById(commentId)).thenReturn(Optional.of(comment()));
        when(commentLikeRepository.existsByIdCommentIdAndIdUserId(commentId, authorId)).thenReturn(false, true);

        service.likeComment(commentId, authorId);
        assertThatThrownBy(() -> service.likeComment(commentId, authorId))
                .isInstanceOf(DuplicateResourceException.class).hasMessage("Already liked");

        verify(commentLikeRepository).save(argThat(like -> like.getId().getCommentId().equals(commentId)
                && like.getId().getUserId().equals(authorId)));
        verify(commentRepository).incrementLikeCount(commentId);
    }

    @Test
    void unlikeOnlyDecrementsForAnExistingLike() {
        when(commentLikeRepository.existsByIdCommentIdAndIdUserId(commentId, authorId)).thenReturn(true, false);

        service.unlikeComment(commentId, authorId);
        service.unlikeComment(commentId, authorId);

        verify(commentLikeRepository).deleteByIdCommentIdAndIdUserId(commentId, authorId);
        verify(commentRepository).decrementLikeCount(commentId);
    }

    private Post post() {
        var post = new Post();
        post.setId(postId);
        post.setAuthorId(postAuthorId);
        return post;
    }

    private Comment comment() {
        var comment = new Comment();
        comment.setId(commentId);
        comment.setPost(post());
        comment.setAuthorId(authorId);
        return comment;
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "unknown"})
    void ownerRootCommentWithMediaUsesDefaultImageAndDoesNotNotifySelf(String rawType) {
        var request = new CreateCommentRequest();
        request.setMediaUrl(" https://example.test/image ");
        request.setMediaType(rawType);
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post()));
        when(commentRepository.save(any())).thenAnswer(call -> {
            Comment saved = call.getArgument(0);
            saved.setId(commentId);
            return saved;
        });

        var response = service.createComment(postId, postAuthorId, request);

        assertThat(response.getContent()).isNull();
        assertThat(response.getParentCommentId()).isNull();
        assertThat(response.getMediaType()).isEqualTo("IMAGE");
        assertThat(response.getMediaUrl()).isEqualTo("https://example.test/image");
        verify(postRepository).incrementCommentCount(postId);
        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void unavailablePostRejectsNewCommentBeforeWrites() {
        assertThatThrownBy(() -> service.createComment(postId, authorId, new CreateCommentRequest()))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Post not found");
        verifyNoInteractions(commentRepository, kafkaTemplate);
        verify(postRepository, never()).incrementCommentCount(postId);
    }

    @Test
    void authorCanDeleteOwnReplyAndOnlyItsPostCounterIsDecremented() {
        var reply = comment();
        reply.setParentCommentId(UUID.randomUUID());
        when(commentRepository.findByIdAndPost_Id(commentId, postId)).thenReturn(Optional.of(reply));

        service.deleteComment(postId, commentId, authorId);

        verify(commentRepository).delete(reply);
        verify(postRepository).decrementCommentCount(postId);
    }

    @Test
    void missingCommentCannotBeDeletedOrLiked() {
        assertThatThrownBy(() -> service.deleteComment(postId, commentId, authorId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Comment not found");
        assertThatThrownBy(() -> service.likeComment(commentId, authorId))
                .isInstanceOf(ContentNotFoundException.class).hasMessage("Comment not found");

        verify(commentRepository, never()).delete(any());
        verify(commentRepository, never()).incrementLikeCount(any());
        verifyNoInteractions(commentLikeRepository, postRepository);
    }

    @Test
    void emptyRootPageDoesNotRunReplyCountOrLikeQueries() {
        var pageable = PageRequest.of(2, 5);
        when(postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)).thenReturn(Optional.of(post()));
        when(commentRepository.findRootCommentsByPostId(postId, pageable)).thenReturn(Page.empty(pageable));

        var result = service.getRootComments(postId, authorId, pageable);

        assertThat(result).isEmpty();
        assertThat(result.getPageable()).isEqualTo(pageable);
        verify(commentRepository, never()).countRepliesByParentIds(any(), any());
        verifyNoInteractions(commentLikeRepository);
    }
}
