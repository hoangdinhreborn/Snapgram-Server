package com.example.auth.service.auth;

import com.example.auth.dto.user.UserMeResponse;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.example.auth.service.auth.AuthTestData.maya;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceCurrentUserTest {
    private static final UUID USER_ID = UUID.fromString("39965317-341c-49fb-b232-e2720e135764");
    private static final String EMAIL = "maya@example.com";
    private static final List<String> ROLES = List.of("USER");
    private static final List<String> PERMISSIONS = List.of("profile:read");

    @Mock private AuthUserRepository userRepository;
    @Mock private JwtService jwtService;
    @Mock private RoleService roleService;

    @InjectMocks private AuthService authService;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = maya(USER_ID);
    }

    @Test
    void currentUserPrefersAdminRoleAndReturnsActiveVerification() {
        List<String> roles = List.of("USER", "MODERATOR", "ADMIN");
        Instant verifiedUntil = Instant.now().plusSeconds(3600);
        Instant createdAt = Instant.parse("2024-05-18T10:15:30Z");
        user.setVerified(true);
        user.setVerifiedUntil(verifiedUntil);
        user.setEmailVerified(true);
        user.setAvatarUrl("https://example.com/avatar.png");
        user.setCreatedAt(createdAt);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        stubRoles(roles);

        UserMeResponse response = authService.getCurrentUser(USER_ID);

        assertThat(response.getRole()).isEqualTo("ADMIN");
        assertThat(response.getRoles()).containsExactlyElementsOf(roles);
        assertThat(response.getPermissions()).containsExactlyElementsOf(PERMISSIONS);
        assertThat(response.getId()).isEqualTo(USER_ID.toString());
        assertThat(response.getUsername()).isEqualTo("maya");
        assertThat(response.getEmail()).isEqualTo(EMAIL);
        assertThat(response.getDisplayName()).isEqualTo("Maya Nguyen");
        assertThat(response.getAvatarUrl()).isEqualTo(user.getAvatarUrl());
        assertThat(response.getCreatedAt()).isEqualTo(createdAt);
        assertThat(response.isEmailVerified()).isTrue();
        assertThat(response.isVerified()).isTrue();
        assertThat(response.getVerifiedUntil()).isEqualTo(verifiedUntil);
    }

    @Test
    void currentUserUsesFirstStaffRoleAndReportsExpiredVerification() {
        user.setVerified(true);
        user.setVerifiedUntil(Instant.now().minusSeconds(3600));
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        stubRoles(List.of("user", "MODERATOR", "SUPPORT"));

        UserMeResponse response = authService.getCurrentUser(USER_ID);

        assertThat(response.getRole()).isEqualTo("MODERATOR");
        assertThat(response.isVerified()).isFalse();
        assertThat(response.getVerifiedUntil()).isEqualTo(user.getVerifiedUntil());
    }

    @Test
    void currentUserFallsBackToStoredRoleAndRequiresVerificationExpiry() {
        user.setRole(Role.ADMIN);
        user.setVerified(true);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        stubRoles(ROLES);

        UserMeResponse response = authService.getCurrentUser(USER_ID);

        assertThat(response.getRole()).isEqualTo("ADMIN");
        assertThat(response.isVerified()).isFalse();
    }

    @Test
    void currentUserDefaultsToUserWhenNoRoleIsAvailable() {
        user.setRole(null);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        stubRoles(List.of());

        UserMeResponse response = authService.getCurrentUser(USER_ID);

        assertThat(response.getRole()).isEqualTo("USER");
        assertThat(response.isVerified()).isFalse();
    }

    @Test
    void currentUserRejectsMissingUser() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.getCurrentUser(USER_ID))
                .isInstanceOf(UserNotFoundException.class)
                .hasMessage("User not found: " + USER_ID);

        verifyNoInteractions(roleService, jwtService);
    }

    private void stubRoles(List<String> roles) {
        when(roleService.getUserRoles(USER_ID)).thenReturn(roles);
        when(roleService.getUserPermissions(USER_ID)).thenReturn(PERMISSIONS);
    }
}
