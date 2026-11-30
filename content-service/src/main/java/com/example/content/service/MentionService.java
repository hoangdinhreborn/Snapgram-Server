package com.example.content.service;

import com.example.content.client.AuthServiceClient;
import com.example.content.client.AuthServiceClient.UserSummary;
import com.example.content.entity.FollowStatus;
import com.example.content.entity.Post;
import com.example.content.entity.UserPrivacyView;
import com.example.content.entity.Visibility;
import com.example.content.repository.CloseFriendRepository;
import com.example.content.repository.FollowRepository;
import com.example.content.repository.UserPrivacyViewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
class MentionService {
    private static final int MAX_MENTIONS = 10;
    // Match the auth username alphabet; don't match inside emails or truncate long tokens.
    private static final Pattern MENTION = Pattern.compile(
            "(?<![\\p{L}\\p{N}_.+@-])@([a-zA-Z0-9._]{3,50})(?![\\p{L}\\p{N}_.@])");

    private final AuthServiceClient authServiceClient;
    private final UserPrivacyViewRepository userPrivacyViewRepository;
    private final FollowRepository followRepository;
    private final CloseFriendRepository closeFriendRepository;

    static List<String> usernames(String text) {
        if (text == null || text.isBlank()) return List.of();
        Set<String> usernames = new LinkedHashSet<>();
        Matcher matcher = MENTION.matcher(text);
        while (usernames.size() < MAX_MENTIONS && matcher.find()) {
            usernames.add(matcher.group(1));
        }
        return List.copyOf(usernames);
    }

    /** Empty optional means lookup or audience verification failed; do not clear persisted mentions. */
    Optional<List<UUID>> resolve(Post post, UUID actorId, String text, Collection<UUID> explicitIds) {
        List<String> names = usernames(text);
        List<UUID> ids = explicitIds == null ? List.of() : explicitIds.stream()
                .filter(Objects::nonNull).filter(id -> !id.equals(actorId))
                .distinct().limit(MAX_MENTIONS).toList();
        if (names.isEmpty() && ids.isEmpty()) return Optional.of(List.of());

        UUID ownerId = post.getAuthorId();
        if (post.getVisibility() == Visibility.PRIVATE) return Optional.of(List.of());
        Audience audience = new Audience(post);
        if (!ownerId.equals(actorId)) {
            Optional<Boolean> actorCanView = audience.canView(actorId);
            if (actorCanView.isEmpty()) return Optional.empty();
            if (!actorCanView.get() || authServiceClient.isMutuallyBlocked(ownerId, actorId)) {
                return Optional.of(List.of());
            }
        }

        Optional<List<UserSummary>> response = authServiceClient.resolveMentions(actorId, names, ids);
        if (response.isEmpty()) return Optional.empty();
        Map<UUID, UserSummary> usersById = usersById(response.get());
        Map<String, UUID> idsByName = new LinkedHashMap<>();
        usersById.forEach((id, user) -> idsByName.putIfAbsent(user.getUsername(), id));
        Set<UUID> candidates = new LinkedHashSet<>();
        for (String name : names) {
            UUID id = idsByName.get(name);
            if (id != null) candidates.add(id);
        }
        for (UUID id : ids) {
            if (usersById.containsKey(id)) candidates.add(id);
        }
        candidates.remove(actorId);

        // Auth resolved against the commenter. For third-party comment recipients also check
        // blocks against the post owner; the owner themselves is always in their post's audience.
        if (!actorId.equals(ownerId)) {
            List<UUID> others = candidates.stream().filter(id -> !id.equals(ownerId)).toList();
            if (!others.isEmpty()) {
                Optional<List<UserSummary>> ownerResponse = authServiceClient.resolveMentions(ownerId, List.of(), others);
                if (ownerResponse.isEmpty()) return Optional.empty();
                Set<UUID> allowed = usersById(ownerResponse.get()).keySet();
                candidates.removeIf(id -> !id.equals(ownerId) && !allowed.contains(id));
            }
        }

        List<UUID> eligible = new ArrayList<>();
        for (UUID id : candidates) {
            Optional<Boolean> canView = audience.canView(id);
            if (canView.isEmpty()) return Optional.empty();
            if (canView.get()) eligible.add(id);
            if (eligible.size() == MAX_MENTIONS) break;
        }
        return Optional.of(eligible);
    }

    boolean canNotifyReplyAuthor(Post post, UUID recipient) {
        return new Audience(post).canView(recipient).orElse(false)
                && !authServiceClient.isMutuallyBlocked(post.getAuthorId(), recipient);
    }

    private static Map<UUID, UserSummary> usersById(List<UserSummary> users) {
        Map<UUID, UserSummary> byId = new LinkedHashMap<>();
        for (UserSummary user : users) {
            if (user == null || user.getId() == null) continue;
            try {
                byId.putIfAbsent(UUID.fromString(user.getId()), user);
            } catch (IllegalArgumentException ignored) {
                // An unusable summary never produces a notification.
            }
        }
        return byId;
    }

    private class Audience {
        private final Post post;
        private Optional<Boolean> privateAccount;

        Audience(Post post) {
            this.post = post;
        }

        Optional<Boolean> canView(UUID userId) {
            UUID ownerId = post.getAuthorId();
            if (ownerId.equals(userId)) return Optional.of(true);
            return switch (post.getVisibility()) {
                case PRIVATE -> Optional.of(false);
                case FOLLOWERS, FOLLOWERS_ONLY -> Optional.of(isAcceptedFollower(userId));
                case CLOSE_FRIENDS -> closeFriendRepository.existsByIdOwnerIdAndIdFriendId(ownerId, userId)
                        ? passesAccountPrivacy(userId) : Optional.of(false);
                case PUBLIC -> passesAccountPrivacy(userId);
            };
        }

        private Optional<Boolean> passesAccountPrivacy(UUID userId) {
            if (privateAccount == null) {
                privateAccount = userPrivacyViewRepository.findById(post.getAuthorId())
                        .map(UserPrivacyView::isPrivate)
                        .or(() -> Optional.ofNullable(authServiceClient.getUserSummary(post.getAuthorId()))
                                .map(UserSummary::isPrivateAccount));
            }
            if (privateAccount.isPresent() && !privateAccount.get()) return Optional.of(true);
            if (isAcceptedFollower(userId)) return Optional.of(true);
            return privateAccount.map(ignored -> false);
        }

        private boolean isAcceptedFollower(UUID userId) {
            return followRepository.existsByFollowerIdAndFollowingIdAndStatus(
                    userId, post.getAuthorId(), FollowStatus.ACCEPTED);
        }
    }
}
