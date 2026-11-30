package com.example.content.service;

import com.example.content.dto.follow.FollowCountsResponse;
import com.example.content.dto.follow.FollowResponse;
import com.example.content.dto.follow.FollowStatusResponse;
import com.example.content.entity.Follow;
import com.example.content.entity.FollowStatus;
import com.example.content.entity.UserPrivacyView;
import com.example.content.event.EventIds;
import com.example.content.event.FollowEvent;
import com.example.content.exception.AccessDeniedException;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.exception.DuplicateResourceException;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.UserPrivacyViewRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class FollowService {

    private static final String TOPIC_FOLLOW = "follow.events";

    private final FollowRepository followRepository;
    private final UserPrivacyViewRepository userPrivacyViewRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final com.example.content.client.AuthServiceClient authServiceClient;
    private final PrivacyAccessService privacyAccessService;

    @Transactional
    public FollowResponse follow(UUID followerId, UUID followingId) {
        if (followerId.equals(followingId)) {
            throw new IllegalArgumentException("You cannot follow yourself");
        }

        if (authServiceClient.isMutuallyBlocked(followerId, followingId)) {
            throw new ContentNotFoundException("User not found");
        }

        if (followRepository.findByFollowerIdAndFollowingId(followerId, followingId).isPresent()) {
            throw new DuplicateResourceException("Already following or request pending");
        }

        // Check target user's privacy setting (with fallback to AuthServiceClient if not yet synced in local view)
        boolean isPrivate = userPrivacyViewRepository.findById(followingId)
                .map(UserPrivacyView::isPrivate)
                .orElseGet(() -> {
                    com.example.content.client.AuthServiceClient.UserSummary summary = authServiceClient.getUserSummary(followingId);
                    boolean priv = summary != null && summary.isPrivateAccount();
                    if (summary != null) {
                        UserPrivacyView v = new UserPrivacyView();
                        v.setUserId(followingId);
                        v.setPrivate(priv);
                        userPrivacyViewRepository.save(v);
                    }
                    return priv;
                });

        FollowStatus status = isPrivate ? FollowStatus.PENDING : FollowStatus.ACCEPTED;

        Follow follow = new Follow();
        follow.setFollowerId(followerId);
        follow.setFollowingId(followingId);
        follow.setStatus(status);
        Follow saved = followRepository.save(follow);

        if (status == FollowStatus.ACCEPTED) {
            publishFollowStatusEvent(
                    saved.getId() != null ? saved.getId().toString() : UUID.randomUUID().toString(),
                    saved.getFollowerId(),
                    saved.getFollowingId(),
                    FollowStatus.ACCEPTED.name());
        } else {
            String pendingEventId = saved.getId() != null
                    ? EventIds.stableFor(TOPIC_FOLLOW, saved.getId().toString(), FollowStatus.PENDING.name())
                    : UUID.randomUUID().toString();
            publishFollowStatusEvent(pendingEventId, saved.getFollowerId(), saved.getFollowingId(), FollowStatus.PENDING.name());
        }

        return toResponse(saved);
    }

    @Transactional
    public void unfollow(UUID followerId, UUID followingId) {
        Follow follow = followRepository.findByFollowerIdAndFollowingId(followerId, followingId)
                .orElseThrow(() -> new ContentNotFoundException("Follow relationship not found"));
        followRepository.delete(follow);
        publishFollowStatusEvent(
                follow.getId() != null ? follow.getId().toString() : UUID.randomUUID().toString(),
                followerId, followingId, "UNFOLLOW");
    }

    @Transactional
    public void removeMutualFollow(UUID userA, UUID userB) {
        removeFollowIfExists(userA, userB);
        removeFollowIfExists(userB, userA);
    }

    private void removeFollowIfExists(UUID followerId, UUID followingId) {
        followRepository.findByFollowerIdAndFollowingId(followerId, followingId)
                .ifPresent(follow -> {
                    followRepository.delete(follow);
                    publishFollowStatusEvent(
                            follow.getId() != null ? follow.getId().toString() : UUID.randomUUID().toString(),
                            followerId, followingId, "UNFOLLOW");
                    log.info("Removed follow relation: {} -> {} due to block", followerId, followingId);
                });
    }

    @Transactional
    public FollowResponse acceptRequest(UUID followId, UUID followingId) {
        Follow follow = followRepository.findById(followId)
                .orElseThrow(() -> new ContentNotFoundException("Follow request not found"));

        if (!follow.getFollowingId().equals(followingId)) {
            throw new AccessDeniedException("This is not your follow request");
        }
        if (follow.getStatus() != FollowStatus.PENDING) {
            throw new IllegalArgumentException("Request is not pending");
        }
        if (authServiceClient.isMutuallyBlocked(follow.getFollowerId(), followingId)) {
            followRepository.delete(follow);
            throw new ContentNotFoundException("User not found");
        }

        follow.setStatus(FollowStatus.ACCEPTED);
        Follow saved = followRepository.save(follow);
        String acceptedEventId = saved.getId() != null
                ? EventIds.stableFor(TOPIC_FOLLOW, saved.getId().toString(), FollowStatus.ACCEPTED.name())
                : UUID.randomUUID().toString();
        publishFollowStatusEvent(acceptedEventId, saved.getFollowerId(), saved.getFollowingId(), FollowStatus.ACCEPTED.name());
        return toResponse(saved);
    }

    /** Auto-accept all pending follow requests when an account switches from Private to Public. */
    @Transactional
    public int acceptAllPendingRequests(UUID followingId) {
        List<Follow> pending = followRepository.findByFollowingIdAndStatus(followingId, FollowStatus.PENDING);
        if (pending.isEmpty()) {
            return 0;
        }
        int accepted = 0;
        for (Follow follow : pending) {
            if (authServiceClient.isMutuallyBlocked(follow.getFollowerId(), followingId)) {
                followRepository.delete(follow);
                continue;
            }
            follow.setStatus(FollowStatus.ACCEPTED);
            Follow saved = followRepository.save(follow);
            String acceptedEventId = saved.getId() != null
                    ? EventIds.stableFor(TOPIC_FOLLOW, saved.getId().toString(), FollowStatus.ACCEPTED.name())
                    : UUID.randomUUID().toString();
            publishFollowStatusEvent(acceptedEventId, saved.getFollowerId(), saved.getFollowingId(), FollowStatus.ACCEPTED.name());
            accepted++;
        }
        log.info("Auto-accepted {} pending follow request(s) for user {} switching to public", accepted, followingId);
        return accepted;
    }

    @Transactional
    public void rejectRequest(UUID followId, UUID followingId) {
        Follow follow = followRepository.findById(followId)
                .orElseThrow(() -> new ContentNotFoundException("Follow request not found"));

        if (!follow.getFollowingId().equals(followingId)) {
            throw new AccessDeniedException("This is not your follow request");
        }
        followRepository.delete(follow);
        publishFollowStatusEvent(
                follow.getId() != null ? follow.getId().toString() : UUID.randomUUID().toString(),
                follow.getFollowerId(), followingId, "REJECTED");
    }

    @Transactional(readOnly = true)
    public Page<FollowResponse> getFollowers(UUID targetUserId, UUID viewerId, Pageable pageable) {
        privacyAccessService.assertCanViewUserContent(targetUserId, viewerId);
        return followRepository.findByFollowingIdAndStatus(targetUserId, FollowStatus.ACCEPTED, pageable)
                .map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public Page<FollowResponse> getFollowing(UUID targetUserId, UUID viewerId, Pageable pageable) {
        privacyAccessService.assertCanViewUserContent(targetUserId, viewerId);
        return followRepository.findByFollowerIdAndStatus(targetUserId, FollowStatus.ACCEPTED, pageable)
                .map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public FollowCountsResponse getFollowCounts(UUID targetUserId, UUID viewerId) {
        if (viewerId != null && !targetUserId.equals(viewerId)
                && authServiceClient.isMutuallyBlocked(viewerId, targetUserId)) {
            return new FollowCountsResponse(0, 0);
        }
        long followers = followRepository.countByFollowingIdAndStatus(targetUserId, FollowStatus.ACCEPTED);
        long following = followRepository.countByFollowerIdAndStatus(targetUserId, FollowStatus.ACCEPTED);
        return new FollowCountsResponse(followers, following);
    }

    @Transactional(readOnly = true)
    public Page<FollowResponse> getPendingRequests(UUID userId, Pageable pageable) {
        return followRepository.findByFollowingIdAndStatusOrderByCreatedAtDesc(userId, FollowStatus.PENDING, pageable)
                .map(this::toResponse);
    }

    /** Trạng thái follow của followerId với followingId: following=true chỉ khi ACCEPTED. */
    @Transactional(readOnly = true)
    public FollowStatusResponse getFollowStatus(UUID followerId, UUID followingId) {
        if (followerId.equals(followingId)) {
            return new FollowStatusResponse(false, "SELF");
        }
        return followRepository.findByFollowerIdAndFollowingId(followerId, followingId)
                .map(f -> new FollowStatusResponse(f.getStatus() == FollowStatus.ACCEPTED, f.getStatus().name()))
                .orElseGet(() -> new FollowStatusResponse(false, null));
    }

    /** Tra cứu batch trạng thái follow (ACCEPTED / PENDING / SELF / null) cho danh sách targetUserIds. */
    @Transactional(readOnly = true)
    public Map<String, FollowStatusResponse> getFollowStatuses(UUID followerId, Collection<UUID> targetUserIds) {
        if (targetUserIds == null || targetUserIds.isEmpty()) {
            return Collections.emptyMap();
        }
        List<UUID> distinct = targetUserIds.stream().distinct().limit(50).toList();
        Map<UUID, Follow> existingByTarget = followRepository.findByFollowerIdAndFollowingIdIn(followerId, distinct)
                .stream()
                .collect(Collectors.toMap(Follow::getFollowingId, Function.identity(), (a, b) -> a));

        Map<String, FollowStatusResponse> result = new HashMap<>(distinct.size());
        for (UUID targetId : distinct) {
            if (followerId.equals(targetId)) {
                result.put(targetId.toString(), new FollowStatusResponse(false, "SELF"));
            } else {
                Follow f = existingByTarget.get(targetId);
                if (f != null) {
                    result.put(targetId.toString(),
                            new FollowStatusResponse(f.getStatus() == FollowStatus.ACCEPTED, f.getStatus().name()));
                } else {
                    result.put(targetId.toString(), new FollowStatusResponse(false, null));
                }
            }
        }
        return result;
    }

    private void publishFollowStatusEvent(String eventId, UUID followerId, UUID followingId, String status) {
        try {
            kafkaTemplate.send(TOPIC_FOLLOW, followerId.toString(), FollowEvent.builder()
                    .eventId(eventId)
                    .followerId(followerId.toString())
                    .followingId(followingId.toString())
                    .status(status)
                    .createdAt(Instant.now())
                    .build());
        } catch (Exception e) {
            log.warn("Failed to publish follow {} event: {}", status, e.getMessage());
        }
    }

    private FollowResponse toResponse(Follow f) {
        return FollowResponse.builder()
                .id(f.getId().toString())
                .followerId(f.getFollowerId().toString())
                .followingId(f.getFollowingId().toString())
                .status(f.getStatus().name())
                .createdAt(f.getCreatedAt())
                .build();
    }
}
