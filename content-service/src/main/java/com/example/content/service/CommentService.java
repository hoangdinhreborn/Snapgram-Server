package com.example.content.service;

import com.example.content.dto.comment.CommentResponse;
import com.example.content.dto.comment.CreateCommentRequest;
import com.example.content.entity.Comment;
import com.example.content.entity.CommentLike;
import com.example.content.entity.Post;
import com.example.content.entity.PostStatus;
import com.example.content.event.ContentInteractionEvent;
import com.example.content.exception.AccessDeniedException;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.exception.DuplicateResourceException;
import com.example.content.repository.CommentLikeRepository;
import com.example.content.repository.CommentRepository;
import com.example.content.repository.PostRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class CommentService {

    private static final String TOPIC_INTERACTION = "content.interaction";

    private final CommentRepository commentRepository;
    private final CommentLikeRepository commentLikeRepository;
    private final PostRepository postRepository;
    private final com.example.content.client.AuthServiceClient authServiceClient;
    private final MentionService mentionService;
    private final NotificationEventPublisher notificationEventPublisher;
    private final PrivacyAccessService privacyAccessService;

    @Transactional
    public CommentResponse createComment(UUID postId, UUID authorId, CreateCommentRequest request) {
        Post post = postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)
                .orElseThrow(() -> new ContentNotFoundException("Post not found"));
        privacyAccessService.assertCanViewPost(post, authorId);

        // Validate parent comment belongs to same post and resolve to root parent if replying to a child (Instagram style - max depth 1)
        UUID resolvedParentId = null;
        UUID repliedToAuthorId = null;
        if (request.getParentCommentId() != null) {
            Comment targetParent = commentRepository.findByIdAndPost_Id(request.getParentCommentId(), postId)
                    .orElseThrow(() -> new ContentNotFoundException("Parent comment not found in this post"));
            repliedToAuthorId = targetParent.getAuthorId();
            resolvedParentId = targetParent.getParentCommentId() != null
                    ? targetParent.getParentCommentId()
                    : targetParent.getId();
        }

        Comment comment = new Comment();
        comment.setPost(post);
        comment.setAuthorId(authorId);
        String rawContent = request.getContent() != null ? request.getContent().trim() : "";
        String mediaUrl = request.getMediaUrl() != null ? request.getMediaUrl().trim() : null;
        if (mediaUrl != null && mediaUrl.isEmpty()) {
            mediaUrl = null;
        }
        if (rawContent.isEmpty() && mediaUrl == null) {
            throw new IllegalArgumentException("Bình luận cần có nội dung hoặc media");
        }
        comment.setContent(rawContent.isEmpty() ? null : rawContent);
        comment.setMediaUrl(mediaUrl);
        // Sticker không có mediaUrl (chỉ emoji) nhưng vẫn cần mediaType để client render lớn
        String requestedType = request.getMediaType();
        boolean hasRequestedType = requestedType != null && !requestedType.isBlank();
        comment.setMediaType(
                (mediaUrl != null || hasRequestedType)
                        ? normalizeMediaType(requestedType)
                        : null
        );
        comment.setParentCommentId(resolvedParentId);
        Comment saved = commentRepository.save(comment);

        postRepository.incrementCommentCount(postId);

        List<UUID> mentioned = mentionService.resolve(post, authorId, saved.getContent(), List.of())
                .orElseGet(List::of);
        for (UUID recipient : mentioned) {
            notificationEventPublisher.mention(postId, saved.getId(), authorId, recipient, saved.getCreatedAt());
        }
        UUID postAuthorId = post.getAuthorId();
        if (postAuthorId != null && !postAuthorId.equals(authorId) && !mentioned.contains(postAuthorId)) {
            publishInteraction(saved, postAuthorId, "COMMENT", saved.getId().toString());
        }
        if (repliedToAuthorId != null && !repliedToAuthorId.equals(authorId) && !repliedToAuthorId.equals(postAuthorId)
                && !mentioned.contains(repliedToAuthorId) && mentionService.canNotifyReplyAuthor(post, repliedToAuthorId)) {
            publishInteraction(saved, repliedToAuthorId, "REPLY", replyEventId(saved.getId()));
        }

        com.example.content.client.AuthServiceClient.UserSummary author = authServiceClient.getUserSummary(authorId);
        return toResponse(saved, false, author);
    }

    private void publishInteraction(Comment comment, UUID targetUserId, String type, String eventId) {
        String postId = comment.getPost().getId().toString();
        notificationEventPublisher.publish(TOPIC_INTERACTION, postId, ContentInteractionEvent.builder()
                .eventId(eventId)
                .userId(comment.getAuthorId().toString())
                .targetUserId(targetUserId.toString())
                .postId(postId)
                .type(type)
                .createdAt(comment.getCreatedAt())
                .build());
    }

    /** Stable, distinct-from-commentId event id so reply notifications stay idempotent. */
    private String replyEventId(UUID commentId) {
        return UUID.nameUUIDFromBytes((commentId + ":reply").getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
    }

    @Transactional(readOnly = true)
    public Page<CommentResponse> getRootComments(UUID postId, UUID requesterId, Pageable pageable) {
        Post post = postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)
                .orElseThrow(() -> new ContentNotFoundException("Post not found"));
        privacyAccessService.assertCanViewPost(post, requesterId);
        Page<Comment> comments = commentRepository.findRootCommentsByPostId(postId, pageable);
        List<UUID> authorIds = comments.getContent().stream().map(Comment::getAuthorId).distinct().toList();
        Map<UUID, com.example.content.client.AuthServiceClient.UserSummary> authorMap =
                authServiceClient.getUsersSummaryMap(authorIds);

        // Số trả lời của từng comment gốc — để client chỉ hiện nút "Xem trả lời" khi thực sự có
        List<UUID> rootIds = comments.getContent().stream().map(Comment::getId).toList();
        Map<UUID, Long> replyCounts = new java.util.HashMap<>();
        if (!rootIds.isEmpty()) {
            for (Object[] row : commentRepository.countRepliesByParentIds(postId, rootIds)) {
                replyCounts.put((UUID) row[0], (Long) row[1]);
            }
        }

        return comments.map(c -> toResponse(
                c,
                commentLikeRepository.existsByIdCommentIdAndIdUserId(c.getId(), requesterId),
                authorMap.get(c.getAuthorId()),
                replyCounts.getOrDefault(c.getId(), 0L)
        ));
    }

    @Transactional(readOnly = true)
    public Page<CommentResponse> getReplies(UUID postId, UUID parentCommentId, UUID requesterId, Pageable pageable) {
        Post post = postRepository.findByIdAndStatusNot(postId, PostStatus.DELETED)
                .orElseThrow(() -> new ContentNotFoundException("Post not found"));
        privacyAccessService.assertCanViewPost(post, requesterId);
        Page<Comment> comments = commentRepository.findReplies(postId, parentCommentId, pageable);
        List<UUID> authorIds = comments.getContent().stream().map(Comment::getAuthorId).distinct().toList();
        Map<UUID, com.example.content.client.AuthServiceClient.UserSummary> authorMap =
                authServiceClient.getUsersSummaryMap(authorIds);
        return comments.map(c -> toResponse(
                c,
                commentLikeRepository.existsByIdCommentIdAndIdUserId(c.getId(), requesterId),
                authorMap.get(c.getAuthorId())
        ));
    }

    @Transactional
    public void deleteComment(UUID postId, UUID commentId, UUID requesterId) {
        Comment comment = commentRepository.findByIdAndPost_Id(commentId, postId)
                .orElseThrow(() -> new ContentNotFoundException("Comment not found"));

        if (!comment.getAuthorId().equals(requesterId)) {
            // Also allow post author to delete
            Post post = comment.getPost();
            if (!post.getAuthorId().equals(requesterId)) {
                throw new AccessDeniedException("You cannot delete this comment");
            }
        }

        commentRepository.delete(comment);
        postRepository.decrementCommentCount(postId);
    }

    @Transactional
    public void likeComment(UUID commentId, UUID userId) {
        commentRepository.findById(commentId)
                .orElseThrow(() -> new ContentNotFoundException("Comment not found"));

        if (commentLikeRepository.existsByIdCommentIdAndIdUserId(commentId, userId)) {
            throw new DuplicateResourceException("Already liked");
        }

        CommentLike.CommentLikeId likeId = new CommentLike.CommentLikeId();
        likeId.setCommentId(commentId);
        likeId.setUserId(userId);
        CommentLike like = new CommentLike();
        like.setId(likeId);
        commentLikeRepository.save(like);
        commentRepository.incrementLikeCount(commentId);
    }

    @Transactional
    public void unlikeComment(UUID commentId, UUID userId) {
        if (!commentLikeRepository.existsByIdCommentIdAndIdUserId(commentId, userId)) {
            return; // Idempotent
        }
        commentLikeRepository.deleteByIdCommentIdAndIdUserId(commentId, userId);
        commentRepository.decrementLikeCount(commentId);
    }

    private CommentResponse toResponse(Comment c, boolean likedByMe,
                                       com.example.content.client.AuthServiceClient.UserSummary author) {
        return toResponse(c, likedByMe, author, null);
    }

    /** Chuẩn hoá loại media của bình luận: IMAGE | GIF | STICKER. */
    private String normalizeMediaType(String raw) {
        if (raw == null || raw.isBlank()) return "IMAGE";
        String value = raw.trim().toUpperCase();
        return switch (value) {
            case "IMAGE", "GIF", "STICKER" -> value;
            default -> "IMAGE";
        };
    }

    private CommentResponse toResponse(Comment c, boolean likedByMe,
                                       com.example.content.client.AuthServiceClient.UserSummary author,
                                       Long replyCount) {
        CommentResponse.CommentResponseBuilder builder = CommentResponse.builder()
                .id(c.getId().toString())
                .postId(c.getPost().getId().toString())
                .authorId(c.getAuthorId().toString())
                .content(c.getContent())
                .mediaUrl(c.getMediaUrl())
                .mediaType(c.getMediaType())
                .parentCommentId(c.getParentCommentId() != null ? c.getParentCommentId().toString() : null)
                .likeCount(c.getLikeCount())
                .likedByMe(likedByMe)
                .replyCount(replyCount)
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt());

        if (author != null) {
            builder.authorUsername(author.getUsername())
                   .authorDisplayName(author.getDisplayName())
                   .authorAvatarUrl(author.getAvatarUrl())
                   .authorVerified(author.isVerified())
                   .authorVerifiedUntil(author.getVerifiedUntil());
        }

        return builder.build();
    }
}
