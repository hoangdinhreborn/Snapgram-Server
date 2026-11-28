package com.example.auth.repository;

import com.example.auth.entity.AuthBlock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import java.sql.Timestamp;

import static com.example.auth.repository.RepositoryFixtures.CUTOFF;
import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthBlockRepositoryTest {
    @Autowired AuthBlockRepository blocks;
    @Autowired RepositoryFixtures data;

    @Test
    void findsBothBlockDirectionsAndDeletesOnlyTheRequestedPair() {
        var viewer = data.user("viewer").getId();
        var outgoing = data.user("outgoing").getId();
        var incoming = data.user("incoming").getId();
        data.block(viewer, outgoing);
        data.block(incoming, viewer);
        data.block(outgoing, incoming);
        data.flushAndClear();

        assertThat(blocks.existsByBlockerIdAndBlockedId(viewer, outgoing)).isTrue();
        assertThat(blocks.existsByBlockerIdAndBlockedId(outgoing, viewer)).isFalse();
        assertThat(blocks.existsByBlockerIdAndBlockedIdOrBlockerIdAndBlockedId(viewer, incoming, incoming, viewer))
                .isTrue();
        assertThat(blocks.findMutualBlockedUserIds(viewer)).containsExactlyInAnyOrder(outgoing, incoming);

        blocks.deleteByBlockerIdAndBlockedId(viewer, outgoing);
        data.flushAndClear();

        assertThat(blocks.findMutualBlockedUserIds(viewer)).containsExactly(incoming);
        assertThat(blocks.existsByBlockerIdAndBlockedId(outgoing, incoming)).isTrue();
    }

    @Test
    void pagesOnlyOutgoingBlocksNewestFirst() {
        var actor = data.user("actor").getId();
        var older = data.user("older").getId();
        var newer = data.user("newer").getId();
        var oldBlock = data.block(actor, older);
        var newBlock = data.block(actor, newer);
        data.block(newer, actor);
        data.flushAndClear();
        data.jdbc().update("UPDATE auth_blocks SET created_at = ? WHERE id = ?",
                Timestamp.from(CUTOFF.minusSeconds(1)), oldBlock.getId());
        data.jdbc().update("UPDATE auth_blocks SET created_at = ? WHERE id = ?",
                Timestamp.from(CUTOFF), newBlock.getId());

        var page = blocks.findAllByBlockerIdOrderByCreatedAtDesc(actor, PageRequest.of(0, 1));
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getSize()).isEqualTo(1);
        assertThat(page.getContent()).extracting(AuthBlock::getBlockedId).containsExactly(newer);
        assertThat(blocks.findAllByBlockerIdOrderByCreatedAtDesc(actor, PageRequest.of(1, 1)).getContent())
                .extracting(AuthBlock::getBlockedId).containsExactly(older);
    }

    @Test
    void deletingUserCascadesBlocksFromBothForeignKeys() {
        var actor = data.user("actor");
        var target = data.user("target");
        data.block(actor.getId(), target.getId());
        data.block(target.getId(), actor.getId());
        data.em().flush();

        data.em().remove(actor);
        data.flushAndClear();

        assertThat(blocks.findAll()).isEmpty();
        assertThat(data.em().find(com.example.auth.entity.AuthUser.class, target.getId())).isNotNull();
    }

    @Test
    void rejectsDuplicateDirectedPair() {
        var actor = data.user("actor").getId();
        var target = data.user("target").getId();
        data.block(actor, target);
        data.flushAndClear();

        assertSqlState("23505", () -> blocks.saveAndFlush(pair(actor, target)));
    }

    @Test
    void rejectsSelfBlockAtDatabaseBoundary() {
        var actor = data.user("actor").getId();

        assertSqlState("23514", () -> blocks.saveAndFlush(pair(actor, actor)));
    }

    private static AuthBlock pair(java.util.UUID blocker, java.util.UUID blocked) {
        var row = new AuthBlock();
        row.setBlockerId(blocker);
        row.setBlockedId(blocked);
        return row;
    }
}
