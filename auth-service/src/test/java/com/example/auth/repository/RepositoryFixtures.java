package com.example.auth.repository;

import com.example.auth.entity.AuthBlock;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.AuthUserRole;
import com.example.auth.entity.Role;
import jakarta.persistence.EntityManager;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

record RepositoryFixtures(EntityManager em, JdbcTemplate jdbc) {
    static final Instant CUTOFF = Instant.parse("2026-01-15T12:00:00Z");

    AuthUser user(String name) {
        return user(name, Role.USER, false, false, CUTOFF);
    }

    AuthUser user(String name, Role role, boolean banned, boolean verified, Instant created) {
        AuthUser user = new AuthUser();
        user.setUsername(name);
        user.setEmail(name + "@example.test");
        user.setPasswordHash("fixture-hash");
        user.setDisplayName(name);
        user.setRole(role);
        user.setBanned(banned);
        user.setEmailVerified(verified);
        em.persist(user);
        em.flush();
        jdbc.update("UPDATE auth_users SET created_at = ? WHERE id = ?", Timestamp.from(created), user.getId());
        em.refresh(user);
        return user;
    }

    AuthUserRole assign(UUID user, String role) {
        AuthUserRole assignment = new AuthUserRole();
        assignment.setUserId(user);
        assignment.setRole(role);
        em.persist(assignment);
        return assignment;
    }

    AuthBlock block(UUID blocker, UUID blocked) {
        AuthBlock block = new AuthBlock();
        block.setBlockerId(blocker);
        block.setBlockedId(blocked);
        em.persist(block);
        return block;
    }

    void flushAndClear() {
        em.flush();
        em.clear();
    }

    static void assertSqlState(String state, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasRootCauseInstanceOf(PSQLException.class)
                .rootCause().asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.type(PSQLException.class))
                .extracting(PSQLException::getSQLState).isEqualTo(state);
    }
}
