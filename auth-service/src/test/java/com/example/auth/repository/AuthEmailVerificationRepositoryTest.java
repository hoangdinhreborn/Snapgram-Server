package com.example.auth.repository;

import com.example.auth.entity.AuthEmailVerification;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.UUID;

import static com.example.auth.repository.RepositoryFixtures.CUTOFF;
import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthEmailVerificationRepositoryTest {
    @Autowired AuthEmailVerificationRepository tokens;
    @Autowired RepositoryFixtures data;

    @Test
    void findsExactHashAndPersistsOptionalMetadata() {
        var owner = data.user("maya").getId();
        var saved = save(owner, "TokenHash", CUTOFF, null);
        saved.setNewEmail("next@example.test");
        tokens.saveAndFlush(saved);
        data.em().clear();

        assertThat(tokens.findByTokenHash("TokenHash")).get().satisfies(token -> {
            assertThat(token.getId()).isEqualTo(saved.getId());
            assertThat(token.getUserId()).isEqualTo(owner);
            assertThat(token.getNewEmail()).isEqualTo("next@example.test");
            assertThat(token.getCreatedAt()).isNotNull();
        });
        assertThat(tokens.findByTokenHash("tokenhash")).isEmpty();
        assertThat(tokens.findByTokenHash("unknown")).isEmpty();
    }

    @Test
    void invalidationTargetsOnlyUnusedUnexpiredTokensOfGivenUser() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        var active = save(owner, "active", CUTOFF.plusSeconds(1), null);
        var boundary = save(owner, "boundary", CUTOFF, null);
        var expired = save(owner, "expired", CUTOFF.minusSeconds(1), null);
        var used = save(owner, "used", CUTOFF.plusSeconds(4), CUTOFF.minusSeconds(4));
        var unrelated = save(other, "unrelated", CUTOFF.plusSeconds(4), null);
        data.flushAndClear();

        tokens.invalidateActiveTokens(owner, CUTOFF);
        data.flushAndClear();

        assertThat(usedAt(active)).isEqualTo(CUTOFF);
        assertThat(usedAt(boundary)).isNull();
        assertThat(usedAt(expired)).isNull();
        assertThat(usedAt(used)).isEqualTo(CUTOFF.minusSeconds(4));
        assertThat(usedAt(unrelated)).isNull();
    }

    @Test
    void cleanupDeletesExpiredRowsAcrossUsersAndRetainsExactCutoff() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        var expired = save(owner, "expired", CUTOFF.minusSeconds(1), null);
        var expiredUsed = save(other, "expired-used", CUTOFF.minusSeconds(5), CUTOFF.minusSeconds(8));
        var boundary = save(owner, "boundary", CUTOFF, null);
        var future = save(other, "future", CUTOFF.plusSeconds(1), null);
        data.flushAndClear();

        tokens.deleteExpired(CUTOFF);
        data.flushAndClear();

        assertThat(tokens.findAll()).extracting(AuthEmailVerification::getId)
                .containsExactlyInAnyOrder(boundary.getId(), future.getId());
        assertThat(tokens.existsById(expired.getId())).isFalse();
        assertThat(tokens.existsById(expiredUsed.getId())).isFalse();
    }

    @Test
    void tokenHashMustBeUniqueAcrossUsers() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        save(owner, "hash", CUTOFF, null);

        assertSqlState("23505", () -> save(other, "hash", CUTOFF, null));
    }

    @Test
    void ownerDeletionCascadesItsTokens() {
        var owner = data.user("maya");
        var token = save(owner.getId(), "owner-hash", CUTOFF, null);

        data.em().remove(owner);
        data.flushAndClear();

        assertThat(tokens.findById(token.getId())).isEmpty();
    }

    private AuthEmailVerification save(UUID owner, String hash, Instant expiry, Instant usedAt) {
        var token = new AuthEmailVerification();
        token.setUserId(owner);
        token.setTokenHash(hash);
        token.setExpiresAt(expiry);
        token.setUsedAt(usedAt);
        return tokens.saveAndFlush(token);
    }

    private Instant usedAt(AuthEmailVerification token) {
        return tokens.findById(token.getId()).orElseThrow().getUsedAt();
    }
}
