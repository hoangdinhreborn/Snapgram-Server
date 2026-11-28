package com.example.auth.repository;

import com.example.auth.entity.AuthNote;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static com.example.auth.repository.RepositoryFixtures.CUTOFF;
import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthNoteRepositoryTest {
    @Autowired AuthNoteRepository notes;
    @Autowired RepositoryFixtures data;

    @Test
    void ordersNotesByCreationAndFiltersExpiredUsingStrictCutoff() {
        var owner = data.user("maya").getId();
        var other = data.user("other").getId();
        var old = save(owner, "old note", CUTOFF.minusSeconds(1));
        var boundary = save(owner, "boundary note", CUTOFF);
        var future = save(other, "unrelated note", CUTOFF.plusSeconds(1));
        data.flushAndClear();
        data.jdbc().update("UPDATE auth_notes SET created_at = ? WHERE id = ?",
                Timestamp.from(CUTOFF.minusSeconds(4)), old.getId());
        data.jdbc().update("UPDATE auth_notes SET created_at = ? WHERE id = ?",
                Timestamp.from(CUTOFF.minusSeconds(2)), boundary.getId());

        assertThat(notes.findAllByUserIdOrderByCreatedAtDesc(owner))
                .extracting(AuthNote::getContent).containsExactly("boundary note", "old note");
        assertThat(notes.findAllByExpiresAtBefore(CUTOFF)).extracting(AuthNote::getId).containsExactly(old.getId());
        assertThat(notes.findAllByUserIdOrderByCreatedAtDesc(UUID.randomUUID())).isEmpty();
        assertThat(notes.findById(future.getId())).isPresent();
    }

    @Test
    void removesNotesWhenTheirOwnerIsDeleted() {
        var owner = data.user("maya");
        var note = save(owner.getId(), "one note", CUTOFF);

        data.em().remove(owner);
        data.flushAndClear();

        assertThat(notes.findById(note.getId())).isEmpty();
    }

    @Test
    void enforcesSixtyCharacterContentLimit() {
        var owner = data.user("maya").getId();
        save(owner, "n".repeat(60), CUTOFF);

        assertSqlState("22001", () -> save(owner, "n".repeat(61), CUTOFF));
    }

    private AuthNote save(UUID owner, String content, Instant expiry) {
        var note = new AuthNote();
        note.setUserId(owner);
        note.setContent(content);
        note.setExpiresAt(expiry);
        return notes.saveAndFlush(note);
    }
}
