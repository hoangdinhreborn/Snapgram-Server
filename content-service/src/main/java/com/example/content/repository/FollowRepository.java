package com.example.content.repository;

import com.example.content.entity.Follow;
import com.example.content.entity.FollowStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FollowRepository extends JpaRepository<Follow, UUID> {

    Optional<Follow> findByFollowerIdAndFollowingId(UUID followerId, UUID followingId);

    List<Follow> findByFollowerIdAndFollowingIdIn(UUID followerId, Collection<UUID> followingIds);

    boolean existsByFollowerIdAndFollowingIdAndStatus(UUID followerId, UUID followingId, FollowStatus status);

    Page<Follow> findByFollowingIdAndStatus(UUID followingId, FollowStatus status, Pageable pageable);

    List<Follow> findByFollowingIdAndStatus(UUID followingId, FollowStatus status);

    Page<Follow> findByFollowerIdAndStatus(UUID followerId, FollowStatus status, Pageable pageable);

    long countByFollowingIdAndStatus(UUID followingId, FollowStatus status);

    long countByFollowerIdAndStatus(UUID followerId, FollowStatus status);

    /** IDs of users that followerId is following with given status */
    @Query("SELECT f.followingId FROM Follow f WHERE f.followerId = :followerId AND f.status = :status")
    List<UUID> findFollowingIdsByStatus(@Param("followerId") UUID followerId, @Param("status") FollowStatus status);

    default List<UUID> findAcceptedFollowingIds(UUID followerId) {
        return findFollowingIdsByStatus(followerId, FollowStatus.ACCEPTED);
    }

    /** IDs of followers for a user with given status */
    @Query("SELECT f.followerId FROM Follow f WHERE f.followingId = :followingId AND f.status = :status")
    List<UUID> findFollowerIdsByStatus(@Param("followingId") UUID followingId, @Param("status") FollowStatus status);

    default List<UUID> findAcceptedFollowerIds(UUID followingId) {
        return findFollowerIdsByStatus(followingId, FollowStatus.ACCEPTED);
    }

    /** Pending follow requests TO a specific user (ordered newest first) */
    Page<Follow> findByFollowingIdAndStatusOrderByCreatedAtDesc(UUID followingId, FollowStatus status, Pageable pageable);
}
