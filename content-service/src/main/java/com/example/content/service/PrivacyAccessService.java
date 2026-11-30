package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.entity.FollowStatus;
import com.example.content.entity.Post;
import com.example.content.entity.Story;
import com.example.content.entity.UserPrivacyView;
import com.example.content.entity.Visibility;
import com.example.content.exception.AccessDeniedException;
import com.example.content.exception.ContentNotFoundException;
import com.example.content.repository.CloseFriendRepository;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.UserPrivacyViewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Single source of truth in content-service for account-level privacy,
 * mutual blocking, and post/story visibility checks.
 */
@Service
@RequiredArgsConstructor
public class PrivacyAccessService {

    private final UserPrivacyViewRepository userPrivacyViewRepository;
    private final FollowRepository followRepository;
    private final CloseFriendRepository closeFriendRepository;
    private final AuthServiceClient authServiceClient;

    public boolean isPrivateAccount(UUID userId) {
        if (userId == null) return false;
        return userPrivacyViewRepository.findById(userId)
                .map(UserPrivacyView::isPrivate)
                .orElseGet(() -> {
                    AuthServiceClient.UserSummary summary = authServiceClient.getUserSummary(userId);
                    return summary != null && summary.isPrivateAccount();
                });
    }

    public boolean isAcceptedFollower(UUID viewerId, UUID ownerId) {
        if (viewerId == null || ownerId == null) return false;
        return followRepository.existsByFollowerIdAndFollowingIdAndStatus(
                viewerId, ownerId, FollowStatus.ACCEPTED);
    }

    public boolean canViewUserContent(UUID ownerId, UUID viewerId) {
        if (ownerId == null) return false;
        if (ownerId.equals(viewerId)) return true;
        if (viewerId != null && authServiceClient.isMutuallyBlocked(viewerId, ownerId)) {
            return false;
        }
        if (!isPrivateAccount(ownerId)) {
            return true;
        }
        return isAcceptedFollower(viewerId, ownerId);
    }

    public void assertCanViewUserContent(UUID ownerId, UUID viewerId) {
        if (ownerId.equals(viewerId)) return;
        if (viewerId != null && authServiceClient.isMutuallyBlocked(viewerId, ownerId)) {
            throw new ContentNotFoundException("User not found");
        }
        if (isPrivateAccount(ownerId) && !isAcceptedFollower(viewerId, ownerId)) {
            throw new AccessDeniedException("This account is private");
        }
    }

    public void assertCanViewPost(Post post, UUID viewerId) {
        UUID authorId = post.getAuthorId();
        if (authorId.equals(viewerId)) return;
        if (viewerId != null && authServiceClient.isMutuallyBlocked(viewerId, authorId)) {
            throw new ContentNotFoundException("Post not found");
        }
        if (post.getVisibility() == Visibility.PRIVATE) {
            throw new AccessDeniedException("This post is private");
        }
        if (isPrivateAccount(authorId) && !isAcceptedFollower(viewerId, authorId)) {
            throw new AccessDeniedException("This account is private");
        }
        if (post.getVisibility() == Visibility.FOLLOWERS || post.getVisibility() == Visibility.FOLLOWERS_ONLY) {
            if (!isAcceptedFollower(viewerId, authorId)) {
                throw new AccessDeniedException("This post is for followers only");
            }
        }
        if (post.getVisibility() == Visibility.CLOSE_FRIENDS) {
            boolean isCloseFriend = viewerId != null
                    && closeFriendRepository.existsByIdOwnerIdAndIdFriendId(authorId, viewerId);
            if (!isCloseFriend) {
                throw new AccessDeniedException("This post is for close friends only");
            }
        }
    }

    public boolean canViewPost(Post post, UUID viewerId) {
        try {
            assertCanViewPost(post, viewerId);
            return true;
        } catch (AccessDeniedException | ContentNotFoundException e) {
            return false;
        }
    }

    public void assertCanViewStory(Story story, UUID viewerId) {
        UUID authorId = story.getAuthorId();
        if (authorId.equals(viewerId)) return;
        if (viewerId != null && authServiceClient.isMutuallyBlocked(viewerId, authorId)) {
            throw new ContentNotFoundException("Story not found");
        }
        if (story.getVisibility() == Visibility.PRIVATE) {
            throw new AccessDeniedException("This story is private");
        }
        if (isPrivateAccount(authorId) && !isAcceptedFollower(viewerId, authorId)) {
            throw new AccessDeniedException("This account is private");
        }
        if (story.getVisibility() == Visibility.FOLLOWERS || story.getVisibility() == Visibility.FOLLOWERS_ONLY) {
            if (!isAcceptedFollower(viewerId, authorId)) {
                throw new AccessDeniedException("This story is for followers only");
            }
        }
        if (story.getVisibility() == Visibility.CLOSE_FRIENDS) {
            boolean isCloseFriend = viewerId != null
                    && closeFriendRepository.existsByIdOwnerIdAndIdFriendId(authorId, viewerId);
            if (!isCloseFriend) {
                throw new AccessDeniedException("This story is for close friends only");
            }
        }
    }

    public Set<UUID> getPrivateAuthorIds() {
        return new HashSet<>(userPrivacyViewRepository.findPrivateUserIds());
    }
}
