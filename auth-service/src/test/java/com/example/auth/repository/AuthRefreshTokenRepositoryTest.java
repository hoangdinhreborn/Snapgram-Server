package com.example.auth.repository;

import com.example.auth.entity.AuthRefreshToken;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.UUID;

import static com.example.auth.repository.RepositoryFixtures.CUTOFF;
import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthRefreshTokenRepositoryTest {
    @Autowired AuthRefreshTokenRepository tokens;
    @Autowired RepositoryFixtures data;

    @Test
    void lookupAndActiveQueriesSeparateRevocationFromExpiration() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        save(owner, "Active", CUTOFF.plusSeconds(1), null);
        save(owner, "expired", CUTOFF.minusSeconds(1), null);
        save(owner, "revoked", CUTOFF.plusSeconds(1), CUTOFF);
        save(other, "unrelated", CUTOFF.plusSeconds(1), null);
        data.flushAndClear();

        assertThat(tokens.findByJti("Active")).get().satisfies(token -> {
            assertThat(token.getUserId()).isEqualTo(owner);
            assertThat(token.getExpiresAt()).isEqualTo(CUTOFF.plusSeconds(1));
            assertThat(token.getRevokedAt()).isNull();
        });
        assertThat(tokens.findByJti("active")).isEmpty();
        assertThat(tokens.findAllByUserId(owner)).extracting(AuthRefreshToken::getJti)
                .containsExactlyInAnyOrder("Active", "expired", "revoked");
        assertThat(tokens.findAllByUserIdAndRevokedAtIsNull(owner)).extracting(AuthRefreshToken::getJti)
                .containsExactlyInAnyOrder("Active", "expired");
        assertThat(tokens.findActiveByUserId(owner)).extracting(AuthRefreshToken::getJti)
                .containsExactlyInAnyOrder("Active", "expired");
        assertThat(tokens.findActiveByUserId(UUID.randomUUID())).isEmpty();
    }

    @Test
    void deletingAllOwnerSessionsLeavesOtherSessionsIntact() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        save(owner, "active", CUTOFF, null);
        save(owner, "revoked", CUTOFF, CUTOFF);
        save(other, "other", CUTOFF, null);
        data.flushAndClear();

        tokens.deleteAllByUserId(owner);
        data.flushAndClear();

        assertThat(tokens.findAllByUserId(owner)).isEmpty();
        assertThat(tokens.findByJti("other")).isPresent();
    }

    @Test
    void rejectsDuplicateJtiAcrossDifferentOwners() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        save(owner, "duplicate", CUTOFF, null);

        assertSqlState("23505", () -> save(other, "duplicate", CUTOFF, null));
    }

    @Test
    void rejectsSessionWithUnknownOwner() {
        assertSqlState("23503", () -> save(UUID.randomUUID(), "orphan", CUTOFF, null));
    }

    @Test
    void ownerDeletionCascadesItsTokens() {
        var owner = data.user("maya");
        var token = save(owner.getId(), "owner-token", CUTOFF, null);

        data.em().remove(owner);
        data.flushAndClear();

        assertThat(tokens.findById(token.getId())).isEmpty();
    }

    private AuthRefreshToken save(UUID owner, String jti, Instant expiry, Instant revokedAt) {
        var token = new AuthRefreshToken();
        token.setUserId(owner);
        token.setJti(jti);
        token.setExpiresAt(expiry);
        token.setRevokedAt(revokedAt);
        token.setTokenHash("fixture-hash");
        return tokens.saveAndFlush(token);
    }
}
