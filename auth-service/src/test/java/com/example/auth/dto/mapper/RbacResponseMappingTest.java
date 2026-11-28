package com.example.auth.dto.mapper;

import com.example.auth.entity.AuthPermission;
import com.example.auth.entity.AuthRole;
import com.example.auth.repository.AuthRoleRepository;
import com.example.auth.repository.AuthUserRoleRepository;
import com.example.auth.service.RbacService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static com.example.auth.dto.mapper.MappingFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RbacResponseMappingTest {
    @Mock AuthRoleRepository roles;
    @Mock AuthUserRoleRepository assignments;
    @InjectMocks RbacService service;

    @Test
    void rolesExposeOrderedPermissionProjectionsAndEmptyCollections() {
        var write = AuthPermission.builder().id(ID).name("USER:WRITE").category("USER_MANAGEMENT")
                .description("Write users").createdAt(CREATED).build();
        var read = AuthPermission.builder().id(ID).name("USER:READ").category("USER_MANAGEMENT")
                .description("Read users").createdAt(CREATED).build();
        var staff = AuthRole.builder().id(ID).name("SUPPORT").description("Support staff").system(false)
                .permissions(Set.of(write, read)).createdAt(CREATED).updatedAt(CREATED).build();
        var member = AuthRole.builder().id(ID).name("USER").system(true).permissions(null).build();
        when(roles.findAllWithPermissions()).thenReturn(List.of(staff, member));
        when(assignments.countByRole("SUPPORT")).thenReturn(4L);

        var json = JSON.valueToTree(service.getAllRoles());

        assertThat(json.size()).isEqualTo(2);
        var role = json.get(0);
        assertThat(role.path("name").asText()).isEqualTo("SUPPORT");
        assertThat(role.path("userCount").asLong()).isEqualTo(4);
        var permissions = role.path("permissions");
        assertThat(permissions.size()).isEqualTo(2);
        assertThat(permissions.get(0).path("name").asText()).isEqualTo("USER:READ");
        assertThat(permissions.get(1).path("name").asText()).isEqualTo("USER:WRITE");
        assertThat(keys(permissions.get(0))).containsExactlyInAnyOrder("id", "name", "category", "description");
        assertThat(permissions.get(0).path("description").asText()).isEqualTo("Read users");
        assertThat(json.get(1).path("permissions").isArray()).isTrue();
        assertThat(json.get(1).path("permissions").size()).isZero();
    }
}
