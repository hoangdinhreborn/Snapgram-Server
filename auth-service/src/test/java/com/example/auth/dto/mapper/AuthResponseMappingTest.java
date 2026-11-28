package com.example.auth.dto.mapper;

import com.example.auth.dto.auth.AuthResponse;
import com.example.auth.entity.Role;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static com.example.auth.dto.mapper.MappingFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthResponseMappingTest {
    @Mock AuthUserRepository users;
    @Mock JwtService jwt;
    @Mock RoleService roles;
    @InjectMocks AuthService service;

    @ParameterizedTest
    @NullSource
    @EnumSource(Role.class)
    void tokenUserProjectionExposesOnlyIdentityFields(Role role) {
        var user = user();
        user.setRole(role);
        when(jwt.getUserId("fixture-access")).thenReturn(ID);
        when(users.findById(ID)).thenReturn(Optional.of(user));

        var json = JSON.valueToTree(service.getUserFromToken("fixture-access"));

        assertThat(keys(json)).containsExactlyInAnyOrder("id", "username", "email", "displayName", "role");
        assertThat(json.path("id").asText()).isEqualTo(ID.toString());
        assertThat(json.path("username").asText()).isEqualTo(user.getUsername());
        assertThat(json.path("email").asText()).isEqualTo(user.getEmail());
        assertThat(json.path("displayName").asText()).isEqualTo(user.getDisplayName());
        assertThat(json.path("role").asText()).isEqualTo(role == null ? "USER" : role.name());
    }

    @Test
    void currentUserProjectionKeepsRolesAndPermissionsAndOmitsInternalState() {
        when(users.findById(ID)).thenReturn(Optional.of(user()));
        when(roles.getUserRoles(ID)).thenReturn(List.of("USER", "SUPPORT"));
        when(roles.getUserPermissions(ID)).thenReturn(List.of("USER:READ", "SUPPORT:TICKET_READ"));

        var json = JSON.valueToTree(service.getCurrentUser(ID));

        assertThat(keys(json)).containsExactlyInAnyOrder("id", "username", "email", "role", "roles",
                "permissions", "displayName", "avatarUrl", "emailVerified", "verified", "createdAt");
        assertThat(json.path("role").asText()).isEqualTo("SUPPORT");
        assertThat(json.path("roles").size()).isEqualTo(2);
        assertThat(json.path("roles").get(0).asText()).isEqualTo("USER");
        assertThat(json.path("roles").get(1).asText()).isEqualTo("SUPPORT");
        assertThat(json.path("permissions").get(0).asText()).isEqualTo("USER:READ");
        assertThat(json.path("permissions").get(1).asText()).isEqualTo("SUPPORT:TICKET_READ");
    }

    @Test
    void pendingTwoFactorPayloadOmitsSessionTokensAndUserProfile() {
        var json = JSON.valueToTree(AuthResponse.builder().requiresTwoFa(true)
                .tempToken("fixture-temporary").build());

        assertThat(keys(json)).containsExactlyInAnyOrder("requiresTwoFa", "tempToken");
        assertThat(json.path("requiresTwoFa").asBoolean()).isTrue();
        assertThat(json.path("tempToken").asText()).isEqualTo("fixture-temporary");
    }
}
