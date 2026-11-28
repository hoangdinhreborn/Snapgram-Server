package com.example.auth.repository;

import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import static com.example.auth.repository.RepositoryFixtures.CUTOFF;
import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthUserRepositoryTest {
    @Autowired AuthUserRepository users;
    @Autowired RepositoryFixtures data;

    @Test
    void persistsNamedEnumAndResolvesExactCaseIdentity() {
        var user = data.user("maya");
        data.flushAndClear();

        assertThat(users.findById(user.getId())).isPresent();
        assertThat(users.findByUsername("maya")).get()
                .extracting(AuthUser::getId).isEqualTo(user.getId());
        assertThat(users.findByEmail("maya@example.test")).isPresent();
        assertThat(users.findByUsername("MAYA")).isEmpty();
        assertThat(users.findByEmail("missing@example.test")).isEmpty();
        assertThat(users.existsByUsername("maya")).isTrue();
        assertThat(users.existsByEmail("MAYA@example.test")).isFalse();
    }

    @Test
    void updatesAccountAndDeletesItById() {
        var user = data.user("maya");
        var id = user.getId();
        data.flushAndClear();
        var loaded = users.findById(id).orElseThrow();
        loaded.setRole(Role.ADMIN);
        loaded.setDisplayName("Maya Nguyen");
        users.saveAndFlush(loaded);
        data.em().clear();

        assertThat(users.findById(id)).get().satisfies(updated -> {
            assertThat(updated.getRole()).isEqualTo(Role.ADMIN);
            assertThat(updated.getDisplayName()).isEqualTo("Maya Nguyen");
            assertThat(updated.getBio()).isNull();
        });
        assertThat(users.existsByRole(Role.ADMIN)).isTrue();
        assertThat(users.existsByEmail("maya@example.test")).isTrue();
        users.deleteById(id);
        data.flushAndClear();
        assertThat(users.findById(id)).isEmpty();
        assertThat(users.existsByRole(Role.ADMIN)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsDuplicateUsernameOrEmail(boolean duplicateEmail) {
        data.user("maya");
        var duplicate = new AuthUser();
        duplicate.setUsername(duplicateEmail ? "other" : "maya");
        duplicate.setEmail(duplicateEmail ? "maya@example.test" : "other@example.test");
        duplicate.setPasswordHash("fixture-hash");

        assertSqlState("23505", () -> users.saveAndFlush(duplicate));
    }

    @Test
    void rejectsNullPasswordHashAtDatabaseBoundary() {
        var user = data.user("maya");

        assertSqlState("23502", () -> data.jdbc().update(
                "UPDATE auth_users SET password_hash = NULL WHERE id = ?", user.getId()));
    }

    @Test
    void countsStatusAndDateAndReturnsOnlyFiveNewestAccounts() {
        data.user("oldest", Role.USER, false, false, CUTOFF.minusSeconds(1));
        data.user("at-cutoff", Role.USER, false, true, CUTOFF);
        data.user("new-one", Role.USER, true, false, CUTOFF.plusSeconds(1));
        data.user("new-two", Role.USER, false, true, CUTOFF.plusSeconds(2)).setTwoFaEnabled(true);
        data.user("new-three", Role.USER, false, false, CUTOFF.plusSeconds(3));
        data.user("new-four", Role.ADMIN, false, true, CUTOFF.plusSeconds(4));
        data.flushAndClear();

        assertThat(users.countByRole(Role.USER)).isEqualTo(5);
        assertThat(users.countByBannedFalse()).isEqualTo(5);
        assertThat(users.countByBannedTrue()).isEqualTo(1);
        assertThat(users.countByTwoFaEnabledTrue()).isEqualTo(1);
        assertThat(users.countByEmailVerifiedTrue()).isEqualTo(3);
        assertThat(users.countByCreatedAtAfter(CUTOFF)).isEqualTo(4);
        assertThat(users.findTop5ByOrderByCreatedAtDesc()).extracting(AuthUser::getUsername)
                .containsExactly("new-four", "new-three", "new-two", "new-one", "at-cutoff");
        var page = users.findByBannedFalseOrderByCreatedAtDesc(PageRequest.of(1, 2));
        assertThat(page.getTotalElements()).isEqualTo(5);
        assertThat(page.getSize()).isEqualTo(2);
        assertThat(page.getContent()).extracting(AuthUser::getUsername).containsExactly("new-two", "at-cutoff");
    }

    @Test
    void generalSearchMatchesUsernameAndDisplayNameRegardlessOfCase() {
        data.user("maya", Role.ADMIN, true, false, CUTOFF);
        data.user("alex").setDisplayName("Studio Maya");
        data.user("unrelated");
        data.flushAndClear();

        var result = users.searchByUsernameOrDisplayName("MaYA", PageRequest.of(0, 1));
        assertThat(result.getTotalElements()).isEqualTo(2);
        assertThat(result.getContent()).extracting(AuthUser::getUsername).containsExactly("alex");
        assertThat(users.searchByUsernameOrDisplayName("absent", PageRequest.of(0, 2))).isEmpty();
        assertThat(users.searchByUsernameOrDisplayName("", PageRequest.of(0, 2)).getTotalElements()).isEqualTo(3);
    }

    @Test
    void standardUserQueriesExcludeBansPrimaryAdminsAndDynamicStaff() {
        var alex = data.user("alex", Role.USER, false, false, CUTOFF);
        alex.setDisplayName("Maya Studio");
        data.assign(alex.getId(), "user");
        data.user("maya", Role.USER, false, false, CUTOFF.plusSeconds(1));
        data.user("maya-banned", Role.USER, true, false, CUTOFF.plusSeconds(2));
        data.user("maya-admin", Role.ADMIN, false, false, CUTOFF.plusSeconds(3));
        var staff = data.user("maya-staff", Role.USER, false, false, CUTOFF.plusSeconds(4));
        data.assign(staff.getId(), "Moderator");
        data.flushAndClear();

        var recent = users.findActiveStandardUsersOrderByCreatedAtDesc(Role.USER, PageRequest.of(0, 1));
        var search = users.searchActiveStandardUsers("MAYA", Role.USER, PageRequest.of(0, 1));
        assertThat(recent.getTotalElements()).isEqualTo(2);
        assertThat(recent.getContent()).extracting(AuthUser::getUsername).containsExactly("maya");
        assertThat(search.getTotalElements()).isEqualTo(2);
        assertThat(search.getContent()).extracting(AuthUser::getUsername).containsExactly("alex");
    }

    @Test
    void viewerQueriesExcludeSelfAndBothBlockDirectionsFromContentAndTotal() {
        var viewer = data.user("maya-viewer");
        var outgoing = data.user("maya-outgoing");
        var incoming = data.user("maya-incoming");
        data.user("maya-a", Role.USER, false, false, CUTOFF);
        data.user("maya-z", Role.USER, false, false, CUTOFF.plusSeconds(1));
        data.user("other", Role.USER, false, false, CUTOFF.minusSeconds(1));
        data.block(viewer.getId(), outgoing.getId());
        data.block(incoming.getId(), viewer.getId());
        data.flushAndClear();

        var recent = users.findActiveStandardUsersWithoutViewerOrderByCreatedAtDesc(
                Role.USER, viewer.getId(), PageRequest.of(0, 1));
        var search = users.searchActiveStandardUsersWithoutViewer(
                "MAYA", Role.USER, viewer.getId(), PageRequest.of(0, 1));
        assertThat(recent.getTotalElements()).isEqualTo(3);
        assertThat(recent.getContent()).extracting(AuthUser::getUsername).containsExactly("maya-z");
        assertThat(search.getTotalElements()).isEqualTo(2);
        assertThat(search.getContent()).extracting(AuthUser::getUsername).containsExactly("maya-a");
    }
}
