package com.example.auth.service.rbac;

import com.example.auth.dto.rbac.CreateRoleRequest;
import com.example.auth.dto.rbac.PermissionResponse;
import com.example.auth.dto.rbac.UpdateRoleRequest;
import com.example.auth.entity.AuthPermission;
import com.example.auth.entity.AuthRole;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.AuthUserRole;
import com.example.auth.entity.Role;
import com.example.auth.exception.DuplicateUserException;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthPermissionRepository;
import com.example.auth.repository.AuthRoleRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.repository.AuthUserRoleRepository;
import com.example.auth.service.RbacService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.support.StaticMessageSource;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RbacServiceTest {
    private static final UUID ROLE_ID = UUID.fromString("5e1fa6e0-2bd3-4ddd-a27b-4276a71ac964");
    private static final UUID USER_ID = UUID.fromString("85488619-01f2-425e-afae-578b795051f1");
    private static final String STAFF = "MODERATOR";
    private static final String READ = "USER:READ";
    private static final String DELETE = "POST:DELETE";

    @Mock private AuthRoleRepository roles;
    @Mock private AuthPermissionRepository permissions;
    @Mock private AuthUserRoleRepository assignments;
    @Mock private AuthUserRepository users;
    private RbacService service;

    @BeforeEach
    void setUp() {
        service = new RbacService(roles, permissions, assignments, users, new StaticMessageSource());
    }

    @Test
    void listsRolesWithCountsAndSortedPermissionNames() {
        AuthRole staff = role(STAFF, false, Set.of(permission(READ), permission(DELETE)));
        when(roles.findAllWithPermissions()).thenReturn(List.of(staff, role("USER", true, null)));
        when(assignments.countByRole(STAFF)).thenReturn(3L);

        var result = service.getAllRoles();

        assertThat(result).hasSize(2);
        assertThat(result.getFirst().getUserCount()).isEqualTo(3L);
        assertThat(result.getFirst().getPermissions()).extracting(PermissionResponse::getName)
                .containsExactly(DELETE, READ);
        assertThat(result.getLast().isSystem()).isTrue();
        assertThat(result.getLast().getPermissions()).isEmpty();
    }

    @Test
    void looksUpRoleById() {
        givenRole(role(STAFF, false, Set.of()));

        var response = service.getRoleById(ROLE_ID);

        assertThat(response.getId()).isEqualTo(ROLE_ID);
        assertThat(response.getName()).isEqualTo(STAFF);
    }

    @Test
    void reportsMissingRoleForEachIdBasedOperation() {
        assertThatThrownBy(() -> service.getRoleById(ROLE_ID))
                .isInstanceOf(UserNotFoundException.class).hasMessage("Role not found with id: " + ROLE_ID);
        assertThatThrownBy(() -> service.updateRole(ROLE_ID, update("SUPPORT", null)))
                .isInstanceOf(UserNotFoundException.class).hasMessage("Role not found with id: " + ROLE_ID);
        assertThatThrownBy(() -> service.deleteRole(ROLE_ID))
                .isInstanceOf(UserNotFoundException.class).hasMessage("Role not found with id: " + ROLE_ID);
        assertThatThrownBy(() -> service.setRolePermissions(ROLE_ID, List.of()))
                .isInstanceOf(UserNotFoundException.class).hasMessage("Role not found with id: " + ROLE_ID);
        verify(roles, never()).save(any());
        verify(roles, never()).delete(any());
    }

    @Test
    void createsNormalizedDynamicRoleWithResolvedPermissions() {
        AuthPermission read = permission(READ);
        when(permissions.findAllById(List.of(read.getId()))).thenReturn(List.of(read));
        when(roles.save(any(AuthRole.class))).thenAnswer(call -> {
            AuthRole role = call.getArgument(0);
            role.setId(ROLE_ID);
            return role;
        });
        var request = create(List.of(read.getId()));

        var response = service.createRole(request);

        assertThat(response.getId()).isEqualTo(ROLE_ID);
        assertThat(response.getName()).isEqualTo(STAFF);
        assertThat(response.getDescription()).isEqualTo("Moderation staff");
        assertThat(response.isSystem()).isFalse();
        assertThat(response.getPermissions()).extracting(PermissionResponse::getName).containsExactly(READ);
        verify(roles).existsByName(STAFF);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void createsRoleWithoutQueryingAnOmittedPermissionList(List<UUID> permissionIds) {
        echoSavedRole();

        var response = service.createRole(create(permissionIds));

        assertThat(response.getPermissions()).isEmpty();
        verifyNoInteractions(permissions);
    }

    @Test
    void rejectsDuplicateRoleBeforeResolvingPermissions() {
        when(roles.existsByName(STAFF)).thenReturn(true);
        var request = create(List.of(UUID.randomUUID()));

        assertThatThrownBy(() -> service.createRole(request))
                .isInstanceOf(DuplicateUserException.class).hasMessage("Role already exists with name: " + STAFF);

        verifyNoInteractions(permissions);
        verify(roles, never()).save(any());
    }

    @Test
    void updatesDynamicRoleNameAndTrimsDescription() {
        AuthRole staff = role(STAFF, false, Set.of());
        givenRole(staff);
        echoSavedRole();

        var response = service.updateRole(ROLE_ID, update(" support ", " Help desk "));

        assertThat(response.getName()).isEqualTo("SUPPORT");
        assertThat(staff.getDescription()).isEqualTo("Help desk");
        verify(roles).save(staff);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {" ", " moderator "})
    void retainsRoleNameAndDescriptionWhenNoRenameOrDescriptionIsRequested(String name) {
        AuthRole staff = role(STAFF, true, Set.of());
        staff.setDescription("Existing text");
        givenRole(staff);
        echoSavedRole();

        var response = service.updateRole(ROLE_ID, update(name, null));

        assertThat(response.getName()).isEqualTo(STAFF);
        assertThat(response.getDescription()).isEqualTo("Existing text");
        verify(roles, never()).existsByName(anyString());
    }

    @Test
    void rejectsRenamingSystemRole() {
        givenRole(role("USER", true, Set.of()));

        assertThatThrownBy(() -> service.updateRole(ROLE_ID, update("MEMBER", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Cannot rename system roles (USER)");

        verify(roles, never()).save(any());
    }

    @Test
    void rejectsRenamingToAnExistingRole() {
        givenRole(role(STAFF, false, Set.of()));
        when(roles.existsByName("SUPPORT")).thenReturn(true);

        assertThatThrownBy(() -> service.updateRole(ROLE_ID, update("support", null)))
                .isInstanceOf(DuplicateUserException.class).hasMessage("Role already exists with name: SUPPORT");

        verify(roles, never()).save(any());
    }

    @Test
    void deletesUnassignedDynamicRole() {
        AuthRole staff = role(STAFF, false, Set.of());
        givenRole(staff);

        service.deleteRole(ROLE_ID);

        verify(roles).delete(staff);
    }

    @Test
    void rejectsDeletionOfAssignedDynamicRole() {
        givenRole(role(STAFF, false, Set.of()));
        when(assignments.countByRole(STAFF)).thenReturn(2L);

        assertThatThrownBy(() -> service.deleteRole(ROLE_ID))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("assigned to 2 user(s)");

        verify(roles, never()).delete(any());
    }

    @Test
    void rejectsDeletionOfSystemRoleBeforeCountingAssignments() {
        givenRole(role("USER", true, Set.of()));

        assertThatThrownBy(() -> service.deleteRole(ROLE_ID))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Cannot delete system roles (USER)");

        verifyNoInteractions(assignments);
        verify(roles, never()).delete(any());
    }

    @Test
    void replacesPreviousPermissionsRatherThanAppending() {
        AuthRole staff = role(STAFF, false, Set.of(permission(READ)));
        AuthPermission delete = permission(DELETE);
        givenRole(staff);
        echoSavedRole();
        when(permissions.findAllById(List.of(delete.getId()))).thenReturn(List.of(delete));

        var result = service.setRolePermissions(ROLE_ID, List.of(delete.getId()));

        assertThat(staff.getPermissions()).containsExactly(delete);
        assertThat(result.getPermissions()).extracting(PermissionResponse::getName).containsExactly(DELETE);
        verify(roles).save(staff);
    }

    @ParameterizedTest
    @NullAndEmptySource
    void clearsPermissionsForNullOrEmptyReplacement(List<UUID> permissionIds) {
        AuthRole staff = role(STAFF, false, Set.of(permission(READ)));
        givenRole(staff);
        echoSavedRole();

        assertThat(service.setRolePermissions(ROLE_ID, permissionIds).getPermissions()).isEmpty();

        assertThat(staff.getPermissions()).isEmpty();
        verifyNoInteractions(permissions);
    }

    @Test
    void effectiveStaffPermissionsMergeRolesAndIgnoreMissingPermissionSets() {
        givenUser(null);
        when(assignments.findByUserId(USER_ID)).thenReturn(List.of(assignment(STAFF), assignment("SUPPORT")));
        when(roles.findByNamesWithPermissions(Set.of(STAFF, "SUPPORT"))).thenReturn(List.of(
                role(STAFF, false, Set.of(permission(READ), permission(DELETE))),
                role("SUPPORT", false, null)));

        var response = service.getUserRolesAndPermissions(USER_ID);

        assertThat(response.getUserId()).isEqualTo(USER_ID);
        assertThat(response.getPrimaryRole()).isEqualTo("USER");
        assertThat(response.getRoles()).containsExactly(STAFF, "SUPPORT");
        assertThat(response.getEffectivePermissions()).containsExactly(DELETE, READ);
        verifyNoInteractions(permissions);
    }

    @Test
    void effectiveAdminPermissionsUseTheFullCatalog() {
        givenUser(Role.ADMIN);
        when(permissions.findAll()).thenReturn(List.of(permission(READ), permission(DELETE)));

        var response = service.getUserRolesAndPermissions(USER_ID);

        assertThat(response.getPrimaryRole()).isEqualTo("ADMIN");
        assertThat(response.getEffectivePermissions()).containsExactly(DELETE, READ);
    }

    @Test
    void effectivePermissionsRejectUnknownUser() {
        assertThatThrownBy(() -> service.getUserRolesAndPermissions(USER_ID))
                .isInstanceOf(UserNotFoundException.class).hasMessage("User not found with id: " + USER_ID);

        verifyNoInteractions(roles, permissions, assignments);
    }

    private void givenRole(AuthRole role) {
        when(roles.findById(ROLE_ID)).thenReturn(Optional.of(role));
    }

    private void echoSavedRole() {
        when(roles.save(any(AuthRole.class))).thenAnswer(call -> call.getArgument(0));
    }

    private void givenUser(Role primaryRole) {
        var user = new AuthUser();
        user.setId(USER_ID);
        user.setRole(primaryRole);
        when(users.findById(USER_ID)).thenReturn(Optional.of(user));
    }

    private static AuthRole role(String name, boolean system, Set<AuthPermission> permissions) {
        return AuthRole.builder().id(ROLE_ID).name(name).system(system).permissions(permissions).build();
    }

    private static AuthPermission permission(String name) {
        return AuthPermission.builder().id(UUID.randomUUID()).name(name).category("USERS").description(name).build();
    }

    private static AuthUserRole assignment(String name) {
        var assignment = new AuthUserRole();
        assignment.setUserId(USER_ID);
        assignment.setRole(name);
        return assignment;
    }

    private static CreateRoleRequest create(List<UUID> permissionIds) {
        var request = new CreateRoleRequest();
        request.setName(" moderator ");
        request.setDescription("Moderation staff");
        request.setPermissionIds(permissionIds);
        return request;
    }

    private static UpdateRoleRequest update(String name, String description) {
        var request = new UpdateRoleRequest();
        request.setName(name);
        request.setDescription(description);
        return request;
    }
}
