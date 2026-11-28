package com.example.auth.service.rbac;

import com.example.auth.entity.AuthPermission;
import com.example.auth.entity.AuthRole;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.AuthUserRole;
import com.example.auth.entity.Role;
import com.example.auth.repository.AuthPermissionRepository;
import com.example.auth.repository.AuthRoleRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.repository.AuthUserRoleRepository;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RoleServiceTest {
    private static final UUID USER_ID = UUID.fromString("7545dd23-0d1c-4b85-a8b5-322f22a37b03");
    private static final String LAST_ADMIN =
            "Cannot remove ADMIN role: at least one administrator must remain in system";

    @Mock private AuthUserRoleRepository assignments;
    @Mock private AuthUserRepository users;
    @Mock private AuthRoleRepository roles;
    @Mock private AuthPermissionRepository permissions;
    @InjectMocks private RoleService service;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = new AuthUser();
        user.setId(USER_ID);
    }

    @Test
    void rolesMergePrimaryAndDynamicAssignmentsAndMatchCaseInsensitively() {
        givenUser(Role.USER);
        when(assignments.findByUserId(USER_ID)).thenReturn(List.of(assignment("USER"), assignment("MODERATOR")));

        assertThat(service.getUserRoles(USER_ID)).containsExactly("USER", "MODERATOR");
        assertThat(service.hasRole(USER_ID, "moderator")).isTrue();
        assertThat(service.isAdmin(USER_ID)).isFalse();
    }

    @Test
    void rolesDefaultToUserWhenPrimaryRoleAndAssignmentsAreMissing() {
        givenUser(null);

        assertThat(service.getUserRoles(USER_ID)).containsExactly("USER");
    }

    @Test
    void adminPermissionsComeFromTheFullPermissionCatalog() {
        givenUser(Role.ADMIN);
        when(permissions.findAll()).thenReturn(List.of(permission("USERS:READ"), permission("POSTS:DELETE")));

        assertThat(service.isAdmin(USER_ID)).isTrue();
        assertThat(service.getUserPermissions(USER_ID)).containsExactlyInAnyOrder("USERS:READ", "POSTS:DELETE");
        verifyNoInteractions(roles);
    }

    @Test
    void staffPermissionsAreSortedAndDeduplicatedAcrossRoles() {
        givenUser(Role.USER);
        when(assignments.findByUserId(USER_ID)).thenReturn(List.of(assignment("MODERATOR")));
        when(roles.findByNamesWithPermissions(Set.of("USER", "MODERATOR"))).thenReturn(List.of(
                AuthRole.builder().permissions(Set.of(permission("USERS:READ"))).build(),
                AuthRole.builder().permissions(Set.of(permission("USERS:READ"), permission("POSTS:DELETE"))).build(),
                AuthRole.builder().permissions(null).build()));

        assertThat(service.getUserPermissions(USER_ID)).containsExactly("POSTS:DELETE", "USERS:READ");
        verifyNoInteractions(permissions);
    }

    @Test
    void assignsNormalizedStaffRoleWithoutChangingPrimaryRole() {
        service.assignRole(USER_ID, "  moderator ");

        assertStoredAssignments(1, "MODERATOR");
        verifyNoInteractions(users);
    }

    @Test
    void makeAdminUpdatesThePrimaryRoleWithoutDuplicatingAnExistingAssignment() {
        givenUser(Role.USER);
        when(assignments.existsByUserIdAndRole(USER_ID, "ADMIN")).thenReturn(true);

        service.makeAdmin(USER_ID);

        assertThat(user.getRole()).isEqualTo(Role.ADMIN);
        verify(users).save(user);
        verify(assignments, never()).save(any());
    }

    @Test
    void removingStaffRoleOnlyDeletesItsNormalizedAssignment() {
        service.removeRole(USER_ID, " moderator ");

        verify(assignments).deleteByUserIdAndRole(USER_ID, "MODERATOR");
        verifyNoInteractions(users);
    }

    @Test
    void removingLastAdminIsRejectedBeforeAnyWrites() {
        givenUser(Role.ADMIN);
        when(users.countByRole(Role.ADMIN)).thenReturn(1L);

        assertThatThrownBy(() -> service.removeAdmin(USER_ID))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(LAST_ADMIN);

        assertThat(user.getRole()).isEqualTo(Role.ADMIN);
        verify(users, never()).save(any());
        verify(assignments, never()).deleteByUserIdAndRole(any(), any());
    }

    @Test
    void removingAdminDemotesPrimaryRoleWhenAnotherAdminRemains() {
        givenUser(Role.ADMIN);
        when(users.countByRole(Role.ADMIN)).thenReturn(2L);

        service.removeAdmin(USER_ID);

        assertThat(user.getRole()).isEqualTo(Role.USER);
        verify(users).save(user);
        verify(assignments).deleteByUserIdAndRole(USER_ID, "ADMIN");
    }

    @Test
    void removingAbsentAdminAssignmentDoesNotRejectANonAdmin() {
        givenUser(Role.USER);
        when(users.countByRole(Role.ADMIN)).thenReturn(1L);

        service.removeAdmin(USER_ID);

        assertThat(user.getRole()).isEqualTo(Role.USER);
        verify(assignments).deleteByUserIdAndRole(USER_ID, "ADMIN");
    }

    @Test
    void syncNormalizesAndReplacesAssignmentsAndPromotesAdmin() {
        givenUser(Role.USER);

        service.syncUserRoles(USER_ID, List.of(" Admin ", "moderator", " MODERATOR ", " "));

        assertThat(user.getRole()).isEqualTo(Role.ADMIN);
        var order = inOrder(users, assignments);
        order.verify(users).save(user);
        order.verify(assignments).deleteByUserId(USER_ID);
        order.verify(assignments, times(2)).save(any());
        assertStoredAssignments(2, "ADMIN", "MODERATOR");
        verify(users, never()).countByRole(Role.ADMIN);
    }

    @Test
    void syncRejectsBlankReplacementForLastAdmin() {
        givenUser(Role.ADMIN);
        when(users.countByRole(Role.ADMIN)).thenReturn(1L);

        assertThatThrownBy(() -> service.syncUserRoles(USER_ID, List.of(" ")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(LAST_ADMIN);

        verify(users, never()).save(any());
        verify(assignments, never()).deleteByUserId(USER_ID);
    }

    @Test
    void syncDefaultsToUserAndCanDemoteWhenAnotherAdminRemains() {
        givenUser(Role.ADMIN);
        when(users.countByRole(Role.ADMIN)).thenReturn(2L);

        service.syncUserRoles(USER_ID, List.of());

        assertThat(user.getRole()).isEqualTo(Role.USER);
        verify(users).save(user);
        assertStoredAssignments(1, "USER");
    }

    @Test
    void syncRetainsAdminWithoutCountingOtherAdministrators() {
        givenUser(Role.ADMIN);

        service.syncUserRoles(USER_ID, List.of("ADMIN"));

        assertThat(user.getRole()).isEqualTo(Role.ADMIN);
        assertStoredAssignments(1, "ADMIN");
        verify(users, never()).countByRole(Role.ADMIN);
    }

    private void givenUser(Role primaryRole) {
        user.setRole(primaryRole);
        when(users.findById(USER_ID)).thenReturn(Optional.of(user));
    }

    private void assertStoredAssignments(int count, String... names) {
        var saved = ArgumentCaptor.forClass(AuthUserRole.class);
        verify(assignments, times(count)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(AuthUserRole::getRole).containsExactlyInAnyOrder(names);
        assertThat(saved.getAllValues()).allSatisfy(role -> {
            assertThat(role.getUserId()).isEqualTo(USER_ID);
            assertThat(role.getCreatedAt()).isNotNull();
        });
    }

    private static AuthUserRole assignment(String role) {
        AuthUserRole assignment = new AuthUserRole();
        assignment.setUserId(USER_ID);
        assignment.setRole(role);
        return assignment;
    }

    private static AuthPermission permission(String name) {
        return AuthPermission.builder().name(name).build();
    }
}
