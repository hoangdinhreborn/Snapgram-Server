package com.example.auth.repository;

import com.example.auth.entity.AuthUserRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthUserRoleRepositoryTest {
    @Autowired AuthUserRoleRepository assignments;
    @Autowired RepositoryFixtures data;

    @Test
    void distinguishesCaseInsensitiveRoleQueriesFromExactDerivedLookups() {
        var staff = data.user("staff").getId();
        var member = data.user("member").getId();
        var otherStaff = data.user("other-staff").getId();
        data.assign(staff, "support");
        data.assign(staff, "MODERATOR");
        data.assign(member, "user");
        data.assign(otherStaff, "SUPPORT");
        data.flushAndClear();

        assertThat(assignments.findByUserId(staff)).extracting(AuthUserRole::getRole)
                .containsExactlyInAnyOrder("support", "MODERATOR");
        assertThat(assignments.findUserIdsByRole("SuPpOrT")).containsExactlyInAnyOrder(staff, otherStaff);
        assertThat(assignments.findNonStandardRoleUserIds()).containsExactlyInAnyOrder(staff, otherStaff);
        assertThat(assignments.hasNonStandardRole(staff)).isTrue();
        assertThat(assignments.hasNonStandardRole(member)).isFalse();
        assertThat(assignments.existsByUserIdAndRole(staff, "support")).isTrue();
        assertThat(assignments.existsByUserIdAndRole(staff, "SUPPORT")).isFalse();
        assertThat(assignments.countByRole("SUPPORT")).isEqualTo(1);
        assertThat(assignments.findUserIdsByRole("unknown")).isEmpty();
    }

    @Test
    void deletesExactRoleOrAllAssignmentsOnlyForGivenUser() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        data.assign(owner, "USER");
        data.assign(owner, "SUPPORT");
        data.assign(other, "SUPPORT");
        data.flushAndClear();

        assignments.deleteByUserIdAndRole(owner, "support");
        assignments.deleteByUserIdAndRole(owner, "USER");
        data.flushAndClear();

        assertThat(assignments.findByUserId(owner)).extracting(AuthUserRole::getRole).containsExactly("SUPPORT");
        assignments.deleteByUserId(owner);
        data.flushAndClear();
        assertThat(assignments.findByUserId(owner)).isEmpty();
        assertThat(assignments.findByUserId(other)).extracting(AuthUserRole::getRole).containsExactly("SUPPORT");
    }

    @Test
    void sameRoleCanBeAssignedToDifferentUsersButNotTwiceToSameUser() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        data.assign(owner, "SUPPORT");
        data.assign(other, "SUPPORT");
        data.flushAndClear();
        var duplicate = new AuthUserRole();
        duplicate.setUserId(owner);
        duplicate.setRole("SUPPORT");

        assertSqlState("23505", () -> assignments.saveAndFlush(duplicate));
    }

    @Test
    void deletingAccountCascadesItsAssignments() {
        var owner = data.user("maya");
        var other = data.user("other");
        data.assign(owner.getId(), "SUPPORT");
        data.assign(other.getId(), "SUPPORT");
        data.em().flush();

        data.em().remove(owner);
        data.flushAndClear();

        assertThat(assignments.findByUserId(owner.getId())).isEmpty();
        assertThat(assignments.findByUserId(other.getId())).extracting(AuthUserRole::getRole)
                .containsExactly("SUPPORT");
    }
}
