package com.example.auth.service;

import com.example.auth.dto.admin.*;
import com.example.auth.dto.auth.*;
import com.example.auth.dto.common.*;
import com.example.auth.dto.rbac.*;
import com.example.auth.dto.user.*;
import com.example.auth.entity.AuthBlock;
import com.example.auth.entity.AuthNote;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthBlockRepository;
import com.example.auth.repository.AuthNoteRepository;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.repository.AuthUserRoleRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class UserService {

    private static final String TOPIC_USER_EVENTS = "user.events";

    private final AuthUserRepository userRepository;
    private final AuthUserRoleRepository userRoleRepository;
    private final AuthBlockRepository blockRepository;
    private final AuthNoteRepository noteRepository;
    private final AuthRefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    // ─────────────────────────────────────────────────────────────
    // Profile
    // ─────────────────────────────────────────────────────────────

    /** Full profile for the authenticated user themselves. */
    @Transactional(readOnly = true)
    public UserProfileResponse getMyProfile(UUID userId) {
        AuthUser user = getUser(userId);
        return toFullProfile(user);
    }

    /** Public profile for viewing another user's page. */
    @Transactional(readOnly = true)
    public UserProfileResponse getPublicProfile(UUID viewerId, String username) {
        AuthUser target = userRepository.findByUsername(username)
                .orElseGet(() -> {
                    try {
                        return userRepository.findById(UUID.fromString(username))
                                .orElseThrow(() -> new UserNotFoundException("User not found"));
                    } catch (IllegalArgumentException e) {
                        throw new UserNotFoundException("User not found");
                    }
                });

        boolean isSelf = viewerId != null && viewerId.equals(target.getId());

        // Target must be an active standard USER account when viewed by others
        if (!isSelf) {
            if (target.isBanned() || target.getRole() != Role.USER || userRoleRepository.hasNonStandardRole(target.getId())) {
                throw new UserNotFoundException("User not found");
            }
        }

        // If either side has blocked the other → 404
        if (viewerId != null && isMutuallyBlocked(viewerId, target.getId())) {
            throw new UserNotFoundException("User not found");
        }

        return toPublicProfile(target, isSelf);
    }

    /** PATCH — only update fields that are non-null in the request. */
    @Transactional
    public UserProfileResponse updateProfile(UUID userId, UpdateProfileRequest request) {
        AuthUser user = getUser(userId);

        if (request.getDisplayName() != null) user.setDisplayName(request.getDisplayName());
        if (request.getAvatarUrl()   != null) user.setAvatarUrl(request.getAvatarUrl());
        if (request.getBio()         != null) user.setBio(request.getBio());
        if (request.getWebsite()     != null) user.setWebsite(request.getWebsite());
        if (request.getPronouns()    != null) user.setPronouns(request.getPronouns());
        if (request.getCategory()    != null) user.setCategory(request.getCategory());

        userRepository.save(user);
        log.info("Profile updated for user {}", userId);
        return toFullProfile(user);
    }

    /** Search users by username / displayName (paginated). Returns recent active users if query is blank. Only standard USER role accounts are returned. */
    @Transactional(readOnly = true)
    public Page<UserProfileResponse> searchUsers(String q, Pageable pageable) {
        return searchUsers(null, q, pageable);
    }

    /** Search users by username / displayName with viewer mutual block exclusion. */
    @Transactional(readOnly = true)
    public Page<UserProfileResponse> searchUsers(UUID viewerId, String q, Pageable pageable) {
        Page<AuthUser> page;
        boolean hasQuery = q != null && !q.trim().isEmpty();

        if (viewerId != null) {
            if (!hasQuery) {
                page = userRepository.findActiveStandardUsersWithoutViewerOrderByCreatedAtDesc(Role.USER, viewerId, pageable);
            } else {
                page = userRepository.searchActiveStandardUsersWithoutViewer(q.trim(), Role.USER, viewerId, pageable);
            }
        } else {
            if (!hasQuery) {
                page = userRepository.findActiveStandardUsersOrderByCreatedAtDesc(Role.USER, pageable);
            } else {
                page = userRepository.searchActiveStandardUsers(q.trim(), Role.USER, pageable);
            }
        }

        return page.map(u -> UserProfileResponse.builder()
                .id(u.getId().toString())
                .username(u.getUsername())
                .displayName(u.getDisplayName())
                .avatarUrl(u.getAvatarUrl())
                .role(u.getRole() != null ? u.getRole().name() : "USER")
                .privateAccount(u.isPrivateAccount())
                .verified(isVerifiedActive(u))
                .verifiedUntil(u.getVerifiedUntil())
                .createdAt(u.getCreatedAt())
                .build());
    }

    /** Batch retrieve public user summaries by IDs. Only active standard USER role accounts are returned. */
    @Transactional(readOnly = true)
    public List<UserSummaryDto> getUsersSummaryBatch(List<UUID> userIds) {
        return getUsersSummaryBatch(null, userIds);
    }

    /** Batch retrieve public user summaries by IDs with viewer mutual block exclusion. */
    @Transactional(readOnly = true)
    public List<UserSummaryDto> getUsersSummaryBatch(UUID viewerId, List<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyList();
        }
        return visibleSummaries(viewerId, userRepository.findAllById(new HashSet<>(userIds)));
    }

    @Transactional(readOnly = true)
    public List<UserSummaryDto> resolveMentions(UUID viewerId, List<String> usernames, List<UUID> userIds) {
        Map<UUID, AuthUser> candidates = new LinkedHashMap<>();
        if (!usernames.isEmpty()) {
            Map<String, AuthUser> byUsername = new HashMap<>();
            userRepository.findByUsernameIn(usernames).forEach(user -> byUsername.put(user.getUsername(), user));
            for (String username : usernames) {
                AuthUser user = byUsername.get(username);
                if (user != null) candidates.put(user.getId(), user);
            }
        }
        if (!userIds.isEmpty()) {
            Map<UUID, AuthUser> byId = new HashMap<>();
            userRepository.findAllById(userIds).forEach(user -> byId.put(user.getId(), user));
            for (UUID id : userIds) {
                AuthUser user = byId.get(id);
                if (user != null) candidates.putIfAbsent(id, user);
            }
        }
        return visibleSummaries(viewerId, List.copyOf(candidates.values())).stream().limit(10).toList();
    }

    private List<UserSummaryDto> visibleSummaries(UUID viewerId, List<AuthUser> users) {
        if (users.isEmpty()) return Collections.emptyList();
        List<UUID> nonStandardUserIds = userRoleRepository.findNonStandardRoleUserIds();
        Set<UUID> excludedIds = new HashSet<>(nonStandardUserIds);

        if (viewerId != null) {
            excludedIds.add(viewerId);
            excludedIds.addAll(blockRepository.findMutualBlockedUserIds(viewerId));
        }

        return users.stream()
                .filter(u -> !u.isBanned() && u.getRole() == Role.USER && !excludedIds.contains(u.getId()))
                .map(u -> UserSummaryDto.builder()
                        .id(u.getId().toString())
                        .username(u.getUsername())
                        .displayName(u.getDisplayName())
                        .avatarUrl(u.getAvatarUrl())
                        .role(u.getRole() != null ? u.getRole().name() : "USER")
                        .privateAccount(u.isPrivateAccount())
                        .verified(isVerifiedActive(u))
                        .verifiedUntil(u.getVerifiedUntil())
                        .build())
                .collect(Collectors.toList());
    }

    // ─────────────────────────────────────────────────────────────
    // Privacy
    // ─────────────────────────────────────────────────────────────

    @Transactional
    public UserProfileResponse updatePrivacy(UUID userId, PrivacySettingRequest request) {
        AuthUser user = getUser(userId);
        user.setPrivateAccount(request.getPrivateAccount());
        userRepository.save(user);
        log.info("Privacy set to {} for user {}", request.getPrivateAccount(), userId);

        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("eventType", "PRIVACY_CHANGED");
            payload.put("userId", userId.toString());
            payload.put("isPrivate", request.getPrivateAccount());
            payload.put("timestamp", Instant.now().toString());
            kafkaTemplate.send(TOPIC_USER_EVENTS, userId.toString(), payload);
        } catch (Exception e) {
            log.warn("Failed to publish user privacy event: {}", e.getMessage());
        }

        return toFullProfile(user);
    }

    // ─────────────────────────────────────────────────────────────
    // Password
    // ─────────────────────────────────────────────────────────────

    @Transactional
    public void changePassword(UUID userId, ChangePasswordRequest request) {
        AuthUser user = getUser(userId);

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new IllegalArgumentException("Current password is incorrect");
        }
        if (passwordEncoder.matches(request.getNewPassword(), user.getPasswordHash())) {
            throw new IllegalArgumentException("New password must differ from the current password");
        }

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);

        // Revoke all existing refresh tokens so all other sessions are invalidated
        revokeAllRefreshTokens(userId);
        log.info("Password changed and all sessions invalidated for user {}", userId);
    }

    // ─────────────────────────────────────────────────────────────
    // Activity Status
    // ─────────────────────────────────────────────────────────────

    @Transactional
    public UserProfileResponse updateActivityStatus(UUID userId, ActivityStatusRequest request) {
        AuthUser user = getUser(userId);
        user.setShowActivityStatus(request.getShowActivityStatus());
        userRepository.save(user);
        log.info("Activity status set to {} for user {}", request.getShowActivityStatus(), userId);
        return toFullProfile(user);
    }

    @Transactional
    public void heartbeat(UUID userId) {
        AuthUser user = getUser(userId);
        user.setLastSeenAt(Instant.now());
        userRepository.save(user);
    }

    // ─────────────────────────────────────────────────────────────
    // Block / Unblock
    // ─────────────────────────────────────────────────────────────

    @Transactional
    public void blockUser(UUID blockerId, UUID targetId) {
        if (blockerId.equals(targetId)) {
            throw new IllegalArgumentException("Cannot block yourself");
        }
        // Ensure target exists
        if (!userRepository.existsById(targetId)) {
            throw new UserNotFoundException("User not found");
        }
        // Idempotent — ignore if already blocked
        if (!blockRepository.existsByBlockerIdAndBlockedId(blockerId, targetId)) {
            AuthBlock block = new AuthBlock();
            block.setBlockerId(blockerId);
            block.setBlockedId(targetId);
            blockRepository.save(block);
            log.info("User {} blocked user {}", blockerId, targetId);

            try {
                Map<String, Object> payload = new HashMap<>();
                payload.put("eventType", "USER_BLOCKED");
                payload.put("blockerId", blockerId.toString());
                payload.put("blockedId", targetId.toString());
                payload.put("timestamp", Instant.now().toString());
                kafkaTemplate.send(TOPIC_USER_EVENTS, blockerId.toString(), payload);
            } catch (Exception e) {
                log.warn("Failed to publish user blocked event: {}", e.getMessage());
            }
        }
    }

    @Transactional
    public void unblockUser(UUID blockerId, UUID targetId) {
        if (blockerId.equals(targetId)) {
            throw new IllegalArgumentException("Cannot unblock yourself");
        }
        blockRepository.deleteByBlockerIdAndBlockedId(blockerId, targetId);
        log.info("User {} unblocked user {}", blockerId, targetId);

        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("eventType", "USER_UNBLOCKED");
            payload.put("blockerId", blockerId.toString());
            payload.put("blockedId", targetId.toString());
            payload.put("timestamp", Instant.now().toString());
            kafkaTemplate.send(TOPIC_USER_EVENTS, blockerId.toString(), payload);
        } catch (Exception e) {
            log.warn("Failed to publish user unblocked event: {}", e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public Page<BlockedUserResponse> getBlockedUsers(UUID blockerId, Pageable pageable) {
        return blockRepository.findAllByBlockerIdOrderByCreatedAtDesc(blockerId, pageable)
                .map(block -> {
                    AuthUser blocked = userRepository.findById(block.getBlockedId())
                            .orElse(null);
                    if (blocked == null) return null;
                    return BlockedUserResponse.builder()
                            .userId(blocked.getId().toString())
                            .username(blocked.getUsername())
                            .displayName(blocked.getDisplayName())
                            .avatarUrl(blocked.getAvatarUrl())
                            .blockedAt(block.getCreatedAt())
                            .build();
                })
                .map(r -> r); // keeps Page type; nulls are filtered at controller layer
    }

    // ─────────────────────────────────────────────────────────────
    // Note
    // ─────────────────────────────────────────────────────────────

    @Transactional
    public NoteResponse upsertNote(UUID userId, NoteRequest request) {
        // Ensure user exists
        getUser(userId);

        // Delete existing notes for this user (only one active note allowed)
        List<AuthNote> existing = noteRepository.findAllByUserIdOrderByCreatedAtDesc(userId);
        if (!existing.isEmpty()) {
            noteRepository.deleteAll(existing);
        }

        AuthNote note = new AuthNote();
        note.setUserId(userId);
        note.setContent(request.getContent());
        note.setExpiresAt(Instant.now().plus(24, ChronoUnit.HOURS));
        noteRepository.save(note);

        log.info("Note upserted for user {}", userId);
        return toNoteResponse(note);
    }

    @Transactional
    public void deleteNote(UUID userId) {
        List<AuthNote> notes = noteRepository.findAllByUserIdOrderByCreatedAtDesc(userId);
        if (!notes.isEmpty()) {
            noteRepository.deleteAll(notes);
            log.info("Note deleted for user {}", userId);
        }
    }

    @Transactional(readOnly = true)
    public NoteResponse getActiveNote(UUID userId) {
        return noteRepository.findAllByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .filter(n -> n.getExpiresAt().isAfter(Instant.now()))
                .findFirst()
                .map(this::toNoteResponse)
                .orElse(null); // null → controller returns 204
    }

    // ─────────────────────────────────────────────────────────────
    // Scheduled cleanup
    // ─────────────────────────────────────────────────────────────

    @Transactional
    public void deleteExpiredNotes() {
        List<AuthNote> expired = noteRepository.findAllByExpiresAtBefore(Instant.now());
        if (!expired.isEmpty()) {
            noteRepository.deleteAll(expired);
            log.info("Deleted {} expired note(s)", expired.size());
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────────────────────

    private AuthUser getUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new UserNotFoundException("User not found"));
    }

    @Transactional(readOnly = true)
    public boolean isMutuallyBlocked(UUID a, UUID b) {
        if (a == null || b == null) return false;
        return blockRepository
                .existsByBlockerIdAndBlockedIdOrBlockerIdAndBlockedId(a, b, b, a);
    }

    @Transactional(readOnly = true)
    public List<UUID> getMutualBlockedUserIds(UUID userId) {
        if (userId == null) return List.of();
        return blockRepository.findMutualBlockedUserIds(userId);
    }

    private void revokeAllRefreshTokens(UUID userId) {
        Instant now = Instant.now();
        refreshTokenRepository.findActiveByUserId(userId)
                .forEach(token -> {
                    token.setRevokedAt(now);
                    refreshTokenRepository.save(token);
                });
    }

    /** Blue Tick còn hiệu lực tại thời điểm đọc — tránh badge tồn tại sau verified_until. */
    private boolean isVerifiedActive(AuthUser u) {
        return u.isVerified()
                && u.getVerifiedUntil() != null
                && u.getVerifiedUntil().isAfter(Instant.now());
    }

    /** Full profile — owner view (includes sensitive settings). */
    private UserProfileResponse toFullProfile(AuthUser u) {
        return UserProfileResponse.builder()
                .id(u.getId().toString())
                .username(u.getUsername())
                .email(u.getEmail())
                .displayName(u.getDisplayName())
                .avatarUrl(u.getAvatarUrl())
                .role(u.getRole() != null ? u.getRole().name() : "USER")
                .bio(u.getBio())
                .website(u.getWebsite())
                .pronouns(u.getPronouns())
                .category(u.getCategory())
                .privateAccount(u.isPrivateAccount())
                .verified(isVerifiedActive(u))
                .verifiedUntil(u.getVerifiedUntil())
                .emailVerified(u.isEmailVerified())
                .twoFaEnabled(u.isTwoFaEnabled())
                .showActivityStatus(u.isShowActivityStatus())
                .lastSeenAt(u.isShowActivityStatus() ? u.getLastSeenAt() : null)
                .createdAt(u.getCreatedAt())
                .build();
    }

    /** Public profile — respects privacy settings. */
    private UserProfileResponse toPublicProfile(AuthUser u, boolean isOwner) {
        boolean isPrivate = u.isPrivateAccount() && !isOwner;
        return UserProfileResponse.builder()
                .id(u.getId().toString())
                .username(u.getUsername())
                .displayName(u.getDisplayName())
                .avatarUrl(u.getAvatarUrl())
                .role(u.getRole() != null ? u.getRole().name() : "USER")
                .privateAccount(u.isPrivateAccount())
                .verified(isVerifiedActive(u))
                .verifiedUntil(u.getVerifiedUntil())
                .createdAt(u.getCreatedAt())
                // Hidden fields when account is private and viewer is not owner
                .bio(isPrivate ? null : u.getBio())
                .website(isPrivate ? null : u.getWebsite())
                .pronouns(isPrivate ? null : u.getPronouns())
                .category(isPrivate ? null : u.getCategory())
                // Activity status
                .lastSeenAt(u.isShowActivityStatus() ? u.getLastSeenAt() : null)
                .build();
    }

    private NoteResponse toNoteResponse(AuthNote note) {
        return NoteResponse.builder()
                .id(note.getId().toString())
                .content(note.getContent())
                .createdAt(note.getCreatedAt())
                .expiresAt(note.getExpiresAt())
                .build();
    }
}
