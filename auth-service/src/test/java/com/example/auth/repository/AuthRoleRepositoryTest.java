package com.example.auth.repository;

import com.example.auth.entity.AuthPermission;
import com.example.auth.entity.AuthRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthRoleRepositoryTest {
    @Autowired AuthRoleRepository roles;
    @Autowired AuthPermissionRepository permissions;
    @Autowired RepositoryFixtures data;

    @Test
    void fetchByNamesLoadsPermissionsAndIncludesRolesWithoutGrants() {
        var first = permission("FIXTURE:READ");
        var second = permission("FIXTURE:WRITE");
        save("FIXTURE_STAFF", Set.of(first, second));
        save("FIXTURE_EMPTY", Set.of());
        data.flushAndClear();

        var loaded = roles.findByNamesWithPermissions(List.of("FIXTURE_STAFF", "FIXTURE_EMPTY", "missing"));
        data.em().clear();

        assertThat(loaded).extracting(AuthRole::getName).containsExactlyInAnyOrder("FIXTURE_STAFF", "FIXTURE_EMPTY");
        assertThat(loaded).filteredOn(row -> row.getName().equals("FIXTURE_STAFF")).singleElement()
                .satisfies(row -> assertThat(row.getPermissions()).extracting(AuthPermission::getName)
                        .containsExactlyInAnyOrder("FIXTURE:READ", "FIXTURE:WRITE"));
        assertThat(loaded).filteredOn(row -> row.getName().equals("FIXTURE_EMPTY")).singleElement()
                .satisfies(row -> assertThat(row.getPermissions()).isEmpty());
        assertThat(roles.findByNamesWithPermissions(List.of())).isEmpty();
    }

    @Test
    void joinedCatalogIsDistinctSortedAndIncludesSeededRoles() {
        save("FIXTURE_Z", Set.of(permission("FIXTURE:READ"), permission("FIXTURE:WRITE")));
        save("FIXTURE_A", Set.of());
        data.flushAndClear();

        var catalog = roles.findAllWithPermissions();
        assertThat(catalog).extracting(AuthRole::getName).contains("ADMIN", "USER");
        assertThat(catalog).filteredOn(row -> row.getName().startsWith("FIXTURE_"))
                .extracting(AuthRole::getName).containsExactly("FIXTURE_A", "FIXTURE_Z");
        assertThat(roles.findByName("FIXTURE_Z")).isPresent();
        assertThat(roles.existsByName("FIXTURE_Z")).isTrue();
        assertThat(roles.findByName("fixture_z")).isEmpty();
        assertThat(roles.existsByName("missing")).isFalse();
    }

    @Test
    void deletingPermissionCascadesOnlyItsJoinRow() {
        var retained = permission("FIXTURE:READ");
        var removed = permission("FIXTURE:WRITE");
        var role = save("FIXTURE_STAFF", Set.of(retained, removed));
        data.flushAndClear();

        data.jdbc().update("DELETE FROM auth_permissions WHERE id = ?", removed.getId());

        assertThat(roles.findByNamesWithPermissions(List.of("FIXTURE_STAFF")))
                .singleElement().satisfies(row -> {
                    assertThat(row.getId()).isEqualTo(role.getId());
                    assertThat(row.getPermissions()).extracting(AuthPermission::getName).containsExactly("FIXTURE:READ");
                });
    }

    @Test
    void deletingRoleDoesNotCascadeDeleteSharedPermission() {
        var shared = permission("FIXTURE:READ");
        var removed = save("FIXTURE_REMOVED", Set.of(shared));
        save("FIXTURE_RETAINED", Set.of(shared));
        data.flushAndClear();

        roles.deleteById(removed.getId());
        data.flushAndClear();

        assertThat(roles.existsByName("FIXTURE_REMOVED")).isFalse();
        assertThat(permissions.findById(shared.getId())).isPresent();
        assertThat(roles.findByNamesWithPermissions(List.of("FIXTURE_RETAINED"))).singleElement()
                .satisfies(row -> assertThat(row.getPermissions()).extracting(AuthPermission::getName)
                        .containsExactly("FIXTURE:READ"));
    }

    @Test
    void rejectsDuplicateRoleName() {
        save("FIXTURE_STAFF", Set.of());

        assertSqlState("23505", () -> save("FIXTURE_STAFF", Set.of()));
    }

    private AuthPermission permission(String name) {
        return permissions.saveAndFlush(AuthPermission.builder().name(name).category("FIXTURE").build());
    }

    private AuthRole save(String name, Set<AuthPermission> grants) {
        return roles.saveAndFlush(AuthRole.builder().name(name).permissions(new HashSet<>(grants)).build());
    }
}
