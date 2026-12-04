package com.example.content.repository;

import com.example.content.entity.Post;
import com.example.content.entity.PostStatus;
import com.example.content.entity.Visibility;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PostRepository extends JpaRepository<Post, UUID> {

    Optional<Post> findByIdAndStatusNot(UUID id, PostStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Post p WHERE p.id = :id AND p.status <> :status")
    Optional<Post> findForUpdate(@Param("id") UUID id, @Param("status") PostStatus status);

    Page<Post> findByAuthorIdAndStatusNotOrderByCreatedAtDesc(UUID authorId, PostStatus status, Pageable pageable);

    long countByAuthorIdAndStatusNot(UUID authorId, PostStatus status);

    Page<Post> findByStatusAndVisibilityOrderByCreatedAtDesc(PostStatus status, Visibility visibility, Pageable pageable);

    @Query("""
            SELECT p FROM Post p
            WHERE p.status = :status AND p.visibility = :visibility
              AND NOT EXISTS (
                  SELECT 1 FROM UserPrivacyView u WHERE u.userId = p.authorId AND u.isPrivate = true
              )
              AND (LOWER(p.caption) LIKE :pattern ESCAPE '!'
                   OR LOWER(p.tags) LIKE :pattern ESCAPE '!'
                   OR CAST(p.id AS string) = :term)
            ORDER BY p.createdAt DESC, p.id DESC
            """)
    Page<Post> searchPosts(@Param("status") PostStatus status,
                           @Param("visibility") Visibility visibility,
                           @Param("pattern") String pattern,
                           @Param("term") String term,
                           Pageable pageable);

    /** Danh sách Reels/Video công khai, mới nhất trước — dùng cho tab Reels có phân trang. */
    @Query("""
            SELECT p FROM Post p
            WHERE p.contentType IN :contentTypes
              AND p.status = :status
              AND p.visibility = :visibility
            ORDER BY p.createdAt DESC
            """)
    Page<Post> findReels(
            @Param("contentTypes") List<com.example.content.entity.PostType> contentTypes,
            @Param("status") PostStatus status,
            @Param("visibility") Visibility visibility,
            Pageable pageable);

    @Query("""
            SELECT p FROM Post p
            WHERE p.contentType IN :contentTypes
              AND p.status = :status
              AND p.visibility = :visibility
              AND p.authorId NOT IN :excludedAuthorIds
            ORDER BY p.createdAt DESC
            """)
    Page<Post> findReelsExcludingAuthors(
            @Param("contentTypes") List<com.example.content.entity.PostType> contentTypes,
            @Param("status") PostStatus status,
            @Param("visibility") Visibility visibility,
            @Param("excludedAuthorIds") List<UUID> excludedAuthorIds,
            Pageable pageable);

    @Query("""
            SELECT p FROM Post p
            WHERE p.status = :status
              AND p.visibility = :visibility
              AND p.authorId NOT IN :excludedAuthorIds
            ORDER BY p.createdAt DESC
            """)
    Page<Post> findPublicPostsExcludingAuthors(
            @Param("status") PostStatus status,
            @Param("visibility") Visibility visibility,
            @Param("excludedAuthorIds") List<UUID> excludedAuthorIds,
            Pageable pageable);

    /** Feed: posts from a list of following user IDs + own, not deleted, with visibility filter */
    @Query("""
            SELECT p FROM Post p
            WHERE p.authorId IN :authorIds
              AND p.status = :status
              AND p.visibility IN :visibilities
            ORDER BY p.createdAt DESC
            """)
    Page<Post> findFeedPosts(@Param("authorIds") List<UUID> authorIds,
                             @Param("status") PostStatus status,
                             @Param("visibilities") List<Visibility> visibilities,
                             Pageable pageable);

    @Query("""
            SELECT p FROM Post p
            WHERE p.authorId = :authorId
              AND p.status != :deletedStatus
              AND p.visibility IN :visibilities
            ORDER BY p.createdAt DESC
            """)
    Page<Post> findPublicPostsByAuthor(@Param("authorId") UUID authorId,
                                       @Param("deletedStatus") PostStatus deletedStatus,
                                       @Param("visibilities") List<Visibility> visibilities,
                                       Pageable pageable);

    @Modifying
    @Query("UPDATE Post p SET p.likeCount = p.likeCount + 1 WHERE p.id = :id")
    void incrementLikeCount(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE Post p SET p.likeCount = GREATEST(p.likeCount - 1, 0) WHERE p.id = :id")
    void decrementLikeCount(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE Post p SET p.commentCount = p.commentCount + 1 WHERE p.id = :id")
    void incrementCommentCount(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE Post p SET p.commentCount = GREATEST(p.commentCount - 1, 0) WHERE p.id = :id")
    void decrementCommentCount(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE Post p SET p.viewCount = p.viewCount + 1 WHERE p.id = :id")
    void incrementViewCount(@Param("id") UUID id);
}
