package com.example.auth.controller;

import com.example.auth.dto.admin.AdminUserResponse;
import com.example.auth.exception.DuplicateUserException;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.service.AdminService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminController.class)
class AdminControllerWebTest extends ControllerWebTestSupport {
    private static final String LIST = ADMIN + "/users";
    private static final String ACCOUNT = LIST + "/" + TARGET;
    private static final String CREATE = """
            {"username":"maya","email":"maya@example.com","password":"sample-password","roles":["SUPPORT"]}
            """;

    @MockitoBean AdminService accounts;

    @Test
    void staffCanListUsersWithBoundFiltersAndCappedPageSize() throws Exception {
        var pageable = PageRequest.of(2, 50, Sort.by(Sort.Direction.ASC, "username"));
        when(accounts.getUsers("maya", "ACTIVE", "SUPPORT", pageable))
                .thenReturn(new PageImpl<>(List.of(account(false)), pageable, 101));

        mvc.perform(authenticated(get(LIST).param("q", "maya").param("status", "ACTIVE")
                        .param("role", "SUPPORT").param("page", "2").param("size", "200")
                        .param("sort", "username,asc"), "MODERATOR"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].id").value(TARGET.toString()))
                .andExpect(jsonPath("$.totalElements").value(101));

        verify(accounts).getUsers("maya", "ACTIVE", "SUPPORT", pageable);
    }

    @Test
    void defaultsSortFieldOrDirectionAndRejectsNonNumericPage() throws Exception {
        var defaults = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt"));
        var emailDescending = PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "email"));
        when(accounts.getUsers(null, null, null, defaults)).thenReturn(new PageImpl<>(List.of()));
        when(accounts.getUsers(null, null, null, emailDescending)).thenReturn(new PageImpl<>(List.of()));

        mvc.perform(admin(get(LIST).param("sort", " "))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(admin(get(LIST).param("sort", "email"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
        mvc.perform(admin(get(LIST).param("page", "invalid"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD_REQUEST"));

        verify(accounts).getUsers(null, null, null, defaults);
        verify(accounts).getUsers(null, null, null, emailDescending);
        verifyNoMoreInteractions(accounts);
    }

    @Test
    void bindsAccountIdAndMapsMissingAccount() throws Exception {
        when(accounts.getUser(TARGET)).thenReturn(account(false))
                .thenThrow(new UserNotFoundException("Account missing"));

        mvc.perform(admin(get(ACCOUNT))).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("maya"))
                .andExpect(jsonPath("$.roles[0]").value("USER"));
        mvc.perform(admin(get(ACCOUNT))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("USER_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Account missing"));

        verify(accounts, times(2)).getUser(TARGET);
    }

    @Test
    void malformedAccountIdIsRejectedBeforeServiceLookup() throws Exception {
        mvc.perform(admin(get(LIST + "/bad-id"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid value 'bad-id' for parameter 'userId'"));

        verifyNoInteractions(accounts);
    }

    @Test
    void createsAccountAndPassesValidatedRequestToService() throws Exception {
        when(accounts.createUser(any())).thenReturn(account(false));

        mvc.perform(admin(post(LIST).contentType(APPLICATION_JSON).content(CREATE)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.email").value("maya@example.com"));

        verify(accounts).createUser(argThat(request -> request.getUsername().equals("maya")
                && request.getEmail().equals("maya@example.com")
                && request.getPassword().equals("sample-password")
                && request.getRoles().equals(List.of("SUPPORT"))));
    }

    @Test
    void invalidCreateFieldsNeverReachService() throws Exception {
        mvc.perform(admin(post(LIST).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"bad\",\"password\":\"short\"}")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[?(@.field == 'username')]").isNotEmpty())
                .andExpect(jsonPath("$.errors[?(@.field == 'email')]").isNotEmpty())
                .andExpect(jsonPath("$.errors[?(@.field == 'password')]").isNotEmpty());

        verifyNoInteractions(accounts);
    }

    @Test
    void mapsDuplicateAccountToConflict() throws Exception {
        when(accounts.createUser(any())).thenThrow(new DuplicateUserException("Email already exists"));

        mvc.perform(admin(post(LIST).contentType(APPLICATION_JSON).content(CREATE)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE_USER"));
    }

    @Test
    void updatesAccountFromPathAndRequestBody() throws Exception {
        when(accounts.updateUser(eq(TARGET), any())).thenReturn(account(false));

        mvc.perform(admin(put(ACCOUNT).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"maya@example.com\",\"emailVerified\":true}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(TARGET.toString()));

        verify(accounts).updateUser(eq(TARGET), argThat(request ->
                Boolean.TRUE.equals(request.getEmailVerified()) && "maya@example.com".equals(request.getEmail())));
    }

    @Test
    void deletesAccountAsAuthenticatedAdmin() throws Exception {
        mvc.perform(admin(delete(ACCOUNT))).andExpect(status().isNoContent()).andExpect(content().string(""));

        verify(accounts).deleteUser(ACTOR, TARGET);
    }

    @Test
    void moderatorsWithRelevantPermissionsCanBanThenUnban() throws Exception {
        when(accounts.banUser(ACTOR, TARGET, "Policy violation")).thenReturn(account(true));
        when(accounts.unbanUser(TARGET)).thenReturn(account(false));

        mvc.perform(authenticated(post(ACCOUNT + "/ban").contentType(APPLICATION_JSON)
                        .content("{\"reason\":\"Policy violation\"}"), "MODERATOR", "USER:BAN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.banned").value(true));
        mvc.perform(authenticated(post(ACCOUNT + "/unban"), "MODERATOR", "USER:UNBAN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.banned").value(false));

        verify(accounts).banUser(ACTOR, TARGET, "Policy violation");
        verify(accounts).unbanUser(TARGET);
    }

    @Test
    void roleAssignmentPermissionAllowsAddingAndRemovingRole() throws Exception {
        when(accounts.assignRole(TARGET, "SUPPORT")).thenReturn(account(false));
        when(accounts.removeRole(TARGET, "SUPPORT")).thenReturn(account(false));

        mvc.perform(authenticated(post(ACCOUNT + "/roles").contentType(APPLICATION_JSON)
                        .content("{\"role\":\"SUPPORT\"}"), "USER", "USER:ROLE_ASSIGN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(TARGET.toString()));
        mvc.perform(authenticated(delete(ACCOUNT + "/roles/SUPPORT"), "USER", "USER:ROLE_ASSIGN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(TARGET.toString()));

        verify(accounts).assignRole(TARGET, "SUPPORT");
        verify(accounts).removeRole(TARGET, "SUPPORT");
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "update", "delete", "ban", "role"})
    void staffWithoutRequiredAuthorityCannotModifyAccounts(String action) throws Exception {
        MockHttpServletRequestBuilder request = switch (action) {
            case "create" -> post(LIST);
            case "update" -> put(ACCOUNT);
            case "delete" -> delete(ACCOUNT);
            case "ban" -> post(ACCOUNT + "/ban");
            default -> post(ACCOUNT + "/roles");
        };

        mvc.perform(authenticated(request, "MODERATOR")).andExpect(status().isForbidden());

        verifyNoInteractions(accounts);
    }

    @Test
    void regularUserCannotListAccounts() throws Exception {
        mvc.perform(member(get(LIST))).andExpect(status().isForbidden());

        verifyNoInteractions(accounts);
    }

    @Test
    void publicBootstrapBindsCredentialsAndMapsServiceRejection() throws Exception {
        String credentials = "{\"usernameOrEmail\":\"maya\",\"secretKey\":\"fixture-secret\"}";
        when(accounts.bootstrapAdmin("maya", "fixture-secret")).thenReturn(account(false))
                .thenThrow(new IllegalArgumentException("Invalid bootstrap secret key"));

        mvc.perform(post(ADMIN + "/bootstrap").contentType(APPLICATION_JSON).content(credentials))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("maya"));
        mvc.perform(post(ADMIN + "/bootstrap").contentType(APPLICATION_JSON).content(credentials))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Invalid bootstrap secret key"));

        verify(accounts, times(2)).bootstrapAdmin("maya", "fixture-secret");
    }

    private static AdminUserResponse account(boolean banned) {
        return AdminUserResponse.builder().id(TARGET).username("maya").email("maya@example.com")
                .role("USER").roles(List.of("USER")).banned(banned).build();
    }
}
