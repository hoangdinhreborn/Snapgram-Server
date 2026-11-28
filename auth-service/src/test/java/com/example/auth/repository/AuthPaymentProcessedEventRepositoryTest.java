package com.example.auth.repository;

import com.example.auth.entity.AuthPaymentProcessedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Timestamp;
import java.util.UUID;

import static com.example.auth.repository.RepositoryFixtures.CUTOFF;
import static com.example.auth.repository.RepositoryFixtures.assertSqlState;
import static org.assertj.core.api.Assertions.assertThat;

@PostgresRepositoryTest
class AuthPaymentProcessedEventRepositoryTest {
    @Autowired AuthPaymentProcessedEventRepository events;
    @Autowired RepositoryFixtures data;

    @Test
    void persistsAssignedEventIdAndSupportsTheIdempotencyLookup() {
        var owner = data.user("maya").getId();
        events.saveAndFlush(event("payment-1", owner));
        data.em().clear();

        assertThat(events.existsById("payment-1")).isTrue();
        assertThat(events.existsById("PAYMENT-1")).isFalse();
        assertThat(events.findById("payment-1")).get().satisfies(row -> {
            assertThat(row.getUserId()).isEqualTo(owner);
            assertThat(row.getProductCode()).isEqualTo("BLUE_TICK");
            assertThat(row.getGrantedUntil()).isEqualTo(CUTOFF);
            assertThat(row.getCreatedAt()).isNotNull();
        });
    }

    @Test
    void eventIdPrimaryKeyPreventsDuplicateInsert() {
        var first = data.user("maya").getId();
        var second = data.user("other").getId();
        events.saveAndFlush(event("payment-1", first));

        assertSqlState("23505", () -> data.jdbc().update(
                "INSERT INTO auth_payment_processed_events (event_id, user_id, product_code, granted_until) "
                        + "VALUES (?, ?, ?, ?)", "payment-1", second, "BLUE_TICK", Timestamp.from(CUTOFF)));
    }

    @Test
    void ownerDeletionCascadesOnlyItsProcessedRecords() {
        var owner = data.user("maya");
        var other = data.user("other");
        events.saveAndFlush(event("payment-1", owner.getId()));
        events.saveAndFlush(event("payment-2", other.getId()));

        data.em().remove(owner);
        data.flushAndClear();

        assertThat(events.findById("payment-1")).isEmpty();
        assertThat(events.existsById("payment-2")).isTrue();
    }

    private static AuthPaymentProcessedEvent event(String id, UUID owner) {
        var row = new AuthPaymentProcessedEvent();
        row.setEventId(id);
        row.setUserId(owner);
        row.setProductCode("BLUE_TICK");
        row.setGrantedUntil(CUTOFF);
        return row;
    }
}
