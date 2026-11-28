package com.example.auth.repository;

import com.example.auth.entity.AuthPermission;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthPermissionRepositoryTest {
    @Autowired AuthPermissionRepository permissions;
    @Autowired RepositoryFixtures data;

    @Test
    void looksUpExactNameAndNullableDescription() {
        var saved = save("FIXTURE:READ", "FIXTURE", null);
        data.em().clear();

        assertThat(permissions.findByName("FIXTURE:READ")).get().satisfies(permission -> {
            assertThat(permission.getId()).isEqualTo(saved.getId());
            assertThat(permission.getDescription()).isNull();
            assertThat(permission.getCreatedAt()).isNotNull();
        });
        assertThat(permissions.findByName("fixture:read")).isEmpty();
    }

    @Test
    void categorySelectionAndCatalogSortUseCategoryThenName() {
        save("FIXTURE:ALPHA", "FIXTURE_Z", "other");
        save("FIXTURE:ZULU", "FIXTURE_A", null);
        save("FIXTURE:BETA", "FIXTURE_A", null);
        data.flushAndClear();

        assertThat(permissions.findByCategoryOrderByCategoryAscNameAsc("FIXTURE_A"))
                .extracting(AuthPermission::getName).containsExactly("FIXTURE:BETA", "FIXTURE:ZULU");
        assertThat(permissions.findByCategoryOrderByCategoryAscNameAsc("fixture_a")).isEmpty();
        assertThat(permissions.findAllByOrderByCategoryAscNameAsc())
                .filteredOn(permission -> permission.getName().startsWith("FIXTURE:"))
                .extracting(AuthPermission::getName)
                .containsExactly("FIXTURE:BETA", "FIXTURE:ZULU", "FIXTURE:ALPHA");
    }

    @Test
    void permissionNameRemainsUniqueAcrossCategories() {
        save("FIXTURE:READ", "FIXTURE_A", null);

        assertSqlState("23505", () -> save("FIXTURE:READ", "FIXTURE_Z", null));
    }

    private AuthPermission save(String name, String category, String description) {
        return permissions.saveAndFlush(AuthPermission.builder().name(name).category(category)
                .description(description).build());
    }
}
