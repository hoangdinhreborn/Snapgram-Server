package com.example.auth.dto.mapper;

import com.example.auth.entity.Role;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.service.AdminDashboardService;
import com.example.auth.service.AdminService;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static com.example.auth.dto.mapper.MappingFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminResponseMappingTest {
    @Mock AuthUserRepository users;
    @Mock RoleService roles;

    @InjectMocks AdminService accounts;
    @InjectMocks AdminDashboardService dashboard;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void adminProjectionsExposeStatusAndRolesWithoutCredentialMaterial(boolean nestedInDashboard) {
        var account = user();
        account.setRole(nestedInDashboard ? null : Role.ADMIN);
        account.setBanned(true);
        account.setBannedAt(CREATED);
        account.setBanReason("Policy violation");
        account.setLastSeenAt(CREATED);
        when(roles.getUserRoles(ID)).thenReturn(List.of("USER", "SUPPORT"));
        if (nestedInDashboard) {
            when(users.findTop5ByOrderByCreatedAtDesc()).thenReturn(List.of(account));
        } else {
            when(users.findById(ID)).thenReturn(Optional.of(account));
        }

        var json = nestedInDashboard
                ? JSON.valueToTree(dashboard.getDashboardStats()).path("recentUsers").get(0)
                : JSON.valueToTree(accounts.getUser(ID));

        assertThat(keys(json)).containsExactlyInAnyOrder("id", "username", "email", "displayName", "avatarUrl",
                "privateAccount", "emailVerified", "twoFaEnabled", "banned", "bannedAt", "banReason",
                "lastSeenAt", "createdAt", "role", "roles");
        assertThat(json.path("id").asText()).isEqualTo(ID.toString());
        assertThat(json.path("banned").asBoolean()).isTrue();
        assertThat(json.path("banReason").asText()).isEqualTo("Policy violation");
        assertThat(json.path("role").asText()).isEqualTo(nestedInDashboard ? "USER" : "ADMIN");
        assertThat(json.path("roles").get(1).asText()).isEqualTo("SUPPORT");
    }
}
