package com.example.auth.service.user;

import com.example.auth.dto.user.UpdateProfileRequest;
import com.example.auth.dto.user.UserProfileResponse;
import com.example.auth.dto.user.UserSummaryDto;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthBlockRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.repository.AuthUserRoleRepository;
import com.example.auth.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceProfileTest {
    private static final UUID ID = UUID.fromString("7fdadf16-d061-4d80-9d2f-556ee141985b");
    private static final UUID VIEWER = UUID.fromString("fdca669a-e45f-4d05-9944-78629f081bcf");
    private static final Instant LAST_SEEN = Instant.parse("2024-05-18T10:15:30Z");

    @Mock private AuthUserRepository users;
    @Mock private AuthUserRoleRepository roles;
    @Mock private AuthBlockRepository blocks;
    @InjectMocks private UserService service;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = new AuthUser();
        user.setId(ID);
        user.setUsername("maya");
        user.setEmail("maya@example.com");
        user.setDisplayName("Maya");
        user.setBio("Illustrator");
        user.setWebsite("https://example.com");
        user.setPronouns("she/her");
        user.setCategory("Art");
        user.setLastSeenAt(LAST_SEEN);
    }

    @Test
    void ownerProfileIncludesPrivateSettingsAndActiveVerification() {
        givenUserId();
        user.setRole(null);
        user.setPrivateAccount(true);
        user.setEmailVerified(true);
        user.setTwoFaEnabled(true);
        user.setVerified(true);
        user.setVerifiedUntil(Instant.now().plusSeconds(3600));

        var profile = service.getMyProfile(ID);

        assertThat(profile.getEmail()).isEqualTo("maya@example.com");
        assertThat(profile.getRole()).isEqualTo("USER");
        assertThat(profile.isEmailVerified()).isTrue();
        assertThat(profile.isTwoFaEnabled()).isTrue();
        assertThat(profile.isPrivateAccount()).isTrue();
        assertThat(profile.isVerified()).isTrue();
        assertThat(profile.getLastSeenAt()).isEqualTo(LAST_SEEN);
    }

    @Test
    void publicViewOfPrivateProfileHidesDetailsAndOwnerAccountSettings() {
        givenUsername();
        user.setPrivateAccount(true);
        user.setEmailVerified(true);
        user.setTwoFaEnabled(true);
        user.setShowActivityStatus(false);
        user.setVerified(true);
        user.setVerifiedUntil(Instant.now().minusSeconds(3600));

        var profile = service.getPublicProfile(null, "maya");

        assertThat(profile.getUsername()).isEqualTo("maya");
        assertThat(profile.isPrivateAccount()).isTrue();
        assertThat(profile.isVerified()).isFalse();
        assertThat(profile.getBio()).isNull();
        assertThat(profile.getWebsite()).isNull();
        assertThat(profile.getPronouns()).isNull();
        assertThat(profile.getCategory()).isNull();
        assertThat(profile.getLastSeenAt()).isNull();
        assertThat(profile.getEmail()).isNull();
        assertThat(profile.isTwoFaEnabled()).isFalse();
        verifyNoInteractions(blocks);
    }

    @Test
    void ownerCanViewPrivateStaffProfileViaUuidFallback() {
        givenUserId();
        user.setRole(Role.ADMIN);
        user.setPrivateAccount(true);
        user.setVerified(true);

        var profile = service.getPublicProfile(ID, ID.toString());

        assertThat(profile.getRole()).isEqualTo("ADMIN");
        assertThat(profile.getBio()).isEqualTo("Illustrator");
        assertThat(profile.getWebsite()).isEqualTo("https://example.com");
        assertThat(profile.getPronouns()).isEqualTo("she/her");
        assertThat(profile.getCategory()).isEqualTo("Art");
        assertThat(profile.getLastSeenAt()).isEqualTo(LAST_SEEN);
        assertThat(profile.isVerified()).isFalse();
        verifyNoInteractions(roles);
    }

    @Test
    void rejectsProfilesForBlockedRelationships() {
        givenUsername();
        when(blocks.existsByBlockerIdAndBlockedIdOrBlockerIdAndBlockedId(VIEWER, ID, ID, VIEWER))
                .thenReturn(true);

        assertProfileMissing(() -> service.getPublicProfile(VIEWER, "maya"));
    }

    @Test
    void rejectsBannedProfileBeforeCheckingDynamicRolesOrBlocks() {
        givenUsername();
        user.setBanned(true);

        assertProfileMissing(() -> service.getPublicProfile(VIEWER, "maya"));

        verifyNoInteractions(roles, blocks);
    }

    @Test
    void unknownUsernameUuidAndOwnerIdAllReturnUserNotFound() {
        assertProfileMissing(() -> service.getPublicProfile(null, "unknown"));
        assertProfileMissing(() -> service.getPublicProfile(null, ID.toString()));
        assertProfileMissing(() -> service.getMyProfile(ID));
    }

    @Test
    void fullProfilePatchPersistsEverySupportedField() {
        givenUserId();
        var request = new UpdateProfileRequest();
        request.setDisplayName("Maya Nguyen");
        request.setAvatarUrl("https://example.com/avatar.png");
        request.setBio("Designer");
        request.setWebsite("https://example.com/portfolio");
        request.setPronouns("they/them");
        request.setCategory("Design");

        var profile = service.updateProfile(ID, request);

        assertThat(profile.getDisplayName()).isEqualTo(request.getDisplayName());
        assertThat(profile.getAvatarUrl()).isEqualTo(request.getAvatarUrl());
        assertThat(profile.getBio()).isEqualTo(request.getBio());
        assertThat(profile.getWebsite()).isEqualTo(request.getWebsite());
        assertThat(profile.getPronouns()).isEqualTo(request.getPronouns());
        assertThat(profile.getCategory()).isEqualTo(request.getCategory());
        verify(users).save(user);
    }

    @Test
    void partialProfilePatchKeepsOmittedFieldsAndAllowsExplicitClearing() {
        givenUserId();
        user.setAvatarUrl("https://example.com/old.png");
        var request = new UpdateProfileRequest();
        request.setBio("");

        var profile = service.updateProfile(ID, request);

        assertThat(profile.getBio()).isEmpty();
        assertThat(profile.getDisplayName()).isEqualTo("Maya");
        assertThat(profile.getAvatarUrl()).isEqualTo("https://example.com/old.png");
        assertThat(profile.getWebsite()).isEqualTo("https://example.com");
        assertThat(profile.getPronouns()).isEqualTo("she/her");
        assertThat(profile.getCategory()).isEqualTo("Art");
        verify(users).save(user);
    }

    @Test
    void nullSearchUsesRecentUsersAndProvidesRoleFallback() {
        var pageable = PageRequest.of(0, 5);
        user.setRole(null);
        when(users.findActiveStandardUsersOrderByCreatedAtDesc(Role.USER, pageable))
                .thenReturn(new PageImpl<>(List.of(user)));

        assertThat(service.searchUsers(null, pageable).getContent())
                .extracting(UserProfileResponse::getRole).containsExactly("USER");
    }

    @Test
    void searchTrimsQueryAndReturnsNoPrivateDetails() {
        var pageable = PageRequest.of(0, 5);
        when(users.searchActiveStandardUsersWithoutViewer("maya", Role.USER, VIEWER, pageable))
                .thenReturn(new PageImpl<>(List.of(user)));

        var page = service.searchUsers(VIEWER, "  maya  ", pageable);

        assertThat(page.getContent()).singleElement().satisfies(profile -> {
            assertThat(profile.getUsername()).isEqualTo("maya");
            assertThat(profile.getEmail()).isNull();
            assertThat(profile.getBio()).isNull();
        });
    }

    @ParameterizedTest
    @NullAndEmptySource
    void blankBatchInputAvoidsRepositoryRequests(List<UUID> ids) {
        assertThat(service.getUsersSummaryBatch(ids)).isEmpty();

        verifyNoInteractions(users, roles, blocks);
    }

    @Test
    void batchDeduplicatesIdsAndFiltersBannedUsers() {
        var banned = new AuthUser();
        banned.setId(VIEWER);
        banned.setBanned(true);
        when(users.findAllById(Set.of(ID, VIEWER))).thenReturn(List.of(banned, user));

        var result = service.getUsersSummaryBatch(List.of(ID, VIEWER, ID));

        assertThat(result).extracting(UserSummaryDto::getId).containsExactly(ID.toString());
        verify(users).findAllById(Set.of(ID, VIEWER));
    }

    private void givenUserId() {
        when(users.findById(ID)).thenReturn(Optional.of(user));
    }

    private void givenUsername() {
        when(users.findByUsername("maya")).thenReturn(Optional.of(user));
    }

    private static void assertProfileMissing(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(UserNotFoundException.class).hasMessage("User not found");
    }
}
