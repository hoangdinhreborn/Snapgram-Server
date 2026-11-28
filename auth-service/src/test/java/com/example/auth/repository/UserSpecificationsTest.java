package com.example.auth.repository;

import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.List;

import static com.example.auth.repository.RepositoryFixtures.CUTOFF;
import static org.assertj.core.api.Assertions.*;

@PostgresRepositoryTest
class UserSpecificationsTest {
    @Autowired AuthUserRepository users;
    @Autowired AuthUserRoleRepository assignments;
    @Autowired RepositoryFixtures data;

    @ParameterizedTest
    @CsvSource({"ACTIVE,active", "banned,banned", "' pending ',pending"})
    void statusFiltersDistinguishBannedAndEmailVerification(String status, String expected) {
        data.user("active", Role.USER, false, true, CUTOFF);
        data.user("banned", Role.USER, true, true, CUTOFF);
        data.user("pending", Role.USER, false, false, CUTOFF);
        data.flushAndClear();

        assertThat(users.findAll(UserSpecifications.filterBy(null, status, null, null)))
                .extracting(AuthUser::getUsername).containsExactly(expected);
    }

    @Test
    void queryMatchesEmailAndDisplayNameAndSupportsSortedPagination() {
        data.user("alex").setEmail("team@studio.test");
        data.user("morgan").setDisplayName("Studio member");
        data.user("other");
        data.flushAndClear();

        var page = users.findAll(UserSpecifications.filterBy(" STUDIO ", null, null, null),
                PageRequest.of(0, 1, Sort.by(Sort.Direction.DESC, "username")));
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).extracting(AuthUser::getUsername).containsExactly("morgan");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "x"})
    void missingOrShortSearchDoesNotFilterResults(String q) {
        data.user("maya");
        data.user("other");
        data.flushAndClear();

        assertThat(users.findAll(UserSpecifications.filterBy(q, null, " ", List.of())))
                .extracting(AuthUser::getUsername).containsExactlyInAnyOrder("maya", "other");
    }

    @Test
    void roleFilterMatchesEitherPrimaryOrDynamicRoleAndRejectsUnknownRole() {
        var dynamic = data.user("dynamic");
        data.assign(dynamic.getId(), "admin");
        data.assign(dynamic.getId(), "support");
        data.user("primary", Role.ADMIN, false, false, CUTOFF);
        data.user("other");
        data.flushAndClear();

        assertThat(users.findAll(UserSpecifications.filterBy(null, null, " admin ",
                assignments.findUserIdsByRole("ADMIN"))))
                .extracting(AuthUser::getUsername).containsExactlyInAnyOrder("dynamic", "primary");
        assertThat(users.findAll(UserSpecifications.filterBy(null, null, "ADMIN", null)))
                .extracting(AuthUser::getUsername).containsExactly("primary");
        assertThat(users.findAll(UserSpecifications.filterBy(null, null, "SUPPORT",
                assignments.findUserIdsByRole("SUPPORT"))))
                .extracting(AuthUser::getUsername).containsExactly("dynamic");
        assertThat(users.findAll(UserSpecifications.filterBy(null, null, "UNKNOWN", List.of()))).isEmpty();
    }

    @Test
    void invalidStatusIsRejected() {
        assertThatThrownBy(() -> users.findAll(UserSpecifications.filterBy(null, "invalid", null, null)))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid status 'invalid'");
    }
}
