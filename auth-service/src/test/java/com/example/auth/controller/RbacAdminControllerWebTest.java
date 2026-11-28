package com.example.auth.controller;

import com.example.auth.dto.admin.AdminUserResponse;
import com.example.auth.dto.rbac.PermissionResponse;
import com.example.auth.dto.rbac.RoleDetailResponse;
import com.example.auth.dto.rbac.UserRolesPermissionsResponse;
import com.example.auth.exception.DuplicateUserException;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.service.AdminService;
import com.example.auth.service.RbacService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(RbacAdminController.class)
class RbacAdminControllerWebTest extends ControllerWebTestSupport {
    private static final String ROLES = ADMIN + "/roles";
    private static final String ROLE = ROLES + "/" + TARGET;
    private static final String USER_ROLES = ADMIN + "/users/" + TARGET + "/roles";

    @MockitoBean RbacService rbac;
    @MockitoBean AdminService accounts;

    @Test
    void listsRolesAndFetchesSpecificRoleByUuid() throws Exception {
        when(rbac.getAllRoles()).thenReturn(List.of(role()));
        when(rbac.getRoleById(TARGET)).thenReturn(role());

        mvc.perform(admin(get(ROLES))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("SUPPORT"));
        mvc.perform(admin(get(ROLE))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(TARGET.toString()))
                .andExpect(jsonPath("$.permissions[0].name").value("USER:READ"));

        verify(rbac).getAllRoles();
        verify(rbac).getRoleById(TARGET);
    }

    @Test
    void createsRoleAndMapsDuplicate() throws Exception {
        String body = "{\"name\":\"SUPPORT\",\"description\":\"Support helpers\"}";
        when(rbac.createRole(any())).thenReturn(role())
                .thenThrow(new DuplicateUserException("Role already exists"));

        mvc.perform(admin(post(ROLES).contentType(APPLICATION_JSON).content(body)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("SUPPORT"));
        mvc.perform(admin(post(ROLES).contentType(APPLICATION_JSON).content(body)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_USER"));

        verify(rbac, times(2)).createRole(argThat(request ->
                "SUPPORT".equals(request.getName()) && "Support helpers".equals(request.getDescription())));
    }

    @Test
    void updatesThenDeletesRole() throws Exception {
        when(rbac.updateRole(eq(TARGET), any())).thenReturn(role());

        mvc.perform(admin(put(ROLE).contentType(APPLICATION_JSON).content("{\"name\":\"SUPPORT\"}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("SUPPORT"));
        mvc.perform(admin(delete(ROLE))).andExpect(status().isNoContent()).andExpect(content().string(""));

        verify(rbac).updateRole(eq(TARGET), argThat(request -> "SUPPORT".equals(request.getName())));
        verify(rbac).deleteRole(TARGET);
    }

    @Test
    void listsGroupedPermissionsThenReplacesRolePermissions() throws Exception {
        when(rbac.getAllPermissionsGrouped()).thenReturn(Map.of("USERS", List.of(permission())));
        when(rbac.setRolePermissions(TARGET, List.of(ACTOR))).thenReturn(role());

        mvc.perform(admin(get(ADMIN + "/permissions"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.USERS[0].name").value("USER:READ"));
        mvc.perform(admin(put(ROLE + "/permissions").contentType(APPLICATION_JSON)
                        .content("{\"permissionIds\":[\"" + ACTOR + "\"]}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.permissions[0].id").value(ACTOR.toString()));

        verify(rbac).setRolePermissions(TARGET, List.of(ACTOR));
    }

    @Test
    void roleAssignmentPermissionCanReadEffectiveRolesAndSyncThem() throws Exception {
        when(rbac.getUserRolesAndPermissions(TARGET)).thenReturn(UserRolesPermissionsResponse.builder()
                .userId(TARGET).primaryRole("USER").roles(List.of("USER", "SUPPORT"))
                .effectivePermissions(List.of("USER:READ")).build());
        when(accounts.syncUserRoles(TARGET, List.of("USER", "SUPPORT")))
                .thenReturn(AdminUserResponse.builder().id(TARGET).roles(List.of("USER", "SUPPORT")).build());

        mvc.perform(authenticated(get(USER_ROLES), "USER", "USER:ROLE_ASSIGN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.effectivePermissions[0]").value("USER:READ"));
        mvc.perform(authenticated(put(USER_ROLES).contentType(APPLICATION_JSON)
                        .content("{\"roles\":[\"USER\",\"SUPPORT\"]}"), "USER", "USER:ROLE_ASSIGN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.roles[1]").value("SUPPORT"));

        verify(rbac).getUserRolesAndPermissions(TARGET);
        verify(accounts).syncUserRoles(TARGET, List.of("USER", "SUPPORT"));
    }

    @Test
    void validatesRoleNameAndRequiredListsBeforeCallingServices() throws Exception {
        mvc.perform(admin(post(ROLES).contentType(APPLICATION_JSON).content("{\"name\":\"invalid role\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("name"));
        mvc.perform(admin(put(ROLE + "/permissions").contentType(APPLICATION_JSON).content("{}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("permissionIds"));
        mvc.perform(admin(put(USER_ROLES).contentType(APPLICATION_JSON).content("{\"roles\":[]}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("roles"));

        verifyNoInteractions(rbac, accounts);
    }

    @Test
    void mapsMissingRoleAndSystemRoleDeleteRejection() throws Exception {
        when(rbac.getRoleById(TARGET)).thenThrow(new UserNotFoundException("Role missing"));
        doThrow(new IllegalArgumentException("Cannot delete system roles (USER)")).when(rbac).deleteRole(TARGET);

        mvc.perform(admin(get(ROLE))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"));
        mvc.perform(admin(delete(ROLE))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Cannot delete system roles (USER)"));
    }

    @Test
    void requiresAdminForCatalogAndRoleAssignmentAuthorityForUserRoles() throws Exception {
        mvc.perform(get(ROLES)).andExpect(status().isForbidden());
        mvc.perform(authenticated(get(ADMIN + "/permissions"), "MODERATOR", "USER:ROLE_ASSIGN"))
                .andExpect(status().isForbidden());
        mvc.perform(authenticated(delete(ROLE), "MODERATOR")).andExpect(status().isForbidden());
        mvc.perform(authenticated(get(USER_ROLES), "MODERATOR")).andExpect(status().isForbidden());

        verifyNoInteractions(rbac, accounts);
    }

    private static RoleDetailResponse role() {
        return RoleDetailResponse.builder().id(TARGET).name("SUPPORT").permissions(List.of(permission())).build();
    }

    private static PermissionResponse permission() {
        return PermissionResponse.builder().id(ACTOR).name("USER:READ").category("USERS").build();
    }
}
