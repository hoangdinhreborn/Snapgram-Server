package com.example.payment.service;

import com.example.payment.entity.PaymentOutbox;
import com.example.payment.entity.PaymentOutboxStatus;
import com.example.payment.repository.PaymentOutboxRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentOutboxStateServiceTest {
    @Mock private PaymentOutboxRepository repository;
    @InjectMocks private PaymentOutboxStateService service;

    @Test
    void claimMarksEachRowProcessingAndSetsLeaseFromQueryTimestamp() {
        var pending = row(0);
        pending.setStatus(PaymentOutboxStatus.PENDING);
        var leased = row(3);
        var rows = new ArrayList<>(List.of(pending, leased));
        var page = PageRequest.of(0, 2);
        var lease = Duration.ofSeconds(30);
        when(repository.findClaimable(eq(PaymentOutboxStatus.PENDING), eq(PaymentOutboxStatus.PROCESSING),
                any(Instant.class), eq(page))).thenReturn(rows);
        when(repository.saveAll(rows)).thenReturn(rows);

        var claimed = service.claimBatch(2, lease);

        var claimTime = ArgumentCaptor.forClass(Instant.class);
        verify(repository).findClaimable(eq(PaymentOutboxStatus.PENDING), eq(PaymentOutboxStatus.PROCESSING),
                claimTime.capture(), eq(page));
        assertThat(claimed).containsExactly(pending, leased)
                .extracting(PaymentOutbox::getAttempts).containsExactly(1, 4);
        assertThat(claimed).allSatisfy(item -> {
            assertThat(item.getStatus()).isEqualTo(PaymentOutboxStatus.PROCESSING);
            assertThat(item.getLeaseUntil()).isEqualTo(claimTime.getValue().plus(lease));
        });
        verify(repository).saveAll(rows);
        rows.clear();
        assertThat(claimed).containsExactly(pending, leased);
    }

    @Test
    void emptyClaimReturnsAnEmptyBatch() {
        when(repository.findClaimable(eq(PaymentOutboxStatus.PENDING), eq(PaymentOutboxStatus.PROCESSING),
                any(Instant.class), eq(PageRequest.of(0, 1)))).thenReturn(List.of());
        when(repository.saveAll(List.of())).thenReturn(List.of());

        assertThat(service.claimBatch(1, Duration.ofSeconds(30))).isEmpty();
    }

    @Test
    void sentClearsLeaseAndPreviousFailureAndRecordsTimestamp() {
        var item = row(2);
        when(repository.findById(item.getId())).thenReturn(Optional.of(item));
        Instant before = Instant.now();

        service.markSent(item.getId());

        assertThat(item.getStatus()).isEqualTo(PaymentOutboxStatus.SENT);
        assertThat(item.getLastError()).isNull();
        assertThat(item.getLeaseUntil()).isNull();
        assertThat(item.getSentAt()).isBetween(before, Instant.now());
        assertThat(item.getAttempts()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"1, 1", "2, 2", "3, 4", "9, 256", "15, 256"})
    void retryReleasesLeaseAndSchedulesBackoffUpToTheShiftLimit(int attempts, long seconds) {
        var item = row(attempts);
        when(repository.findById(item.getId())).thenReturn(Optional.of(item));
        Instant before = Instant.now();

        service.markFailed(item.getId(), "broker unavailable", 16);

        assertThat(item.getStatus()).isEqualTo(PaymentOutboxStatus.PENDING);
        assertThat(item.getNextAttemptAt()).isBetween(before.plusSeconds(seconds), Instant.now().plusSeconds(seconds));
        assertThat(item.getLastError()).isEqualTo("broker unavailable");
        assertThat(item.getLeaseUntil()).isNull();
        assertThat(item.getAttempts()).isEqualTo(attempts);
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 4})
    void failedRowAtOrBeyondRetryLimitIsNotRescheduled(int attempts) {
        var item = row(attempts);
        var scheduled = item.getNextAttemptAt();
        when(repository.findById(item.getId())).thenReturn(Optional.of(item));

        service.markFailed(item.getId(), "permanent failure", 3);

        assertThat(item.getStatus()).isEqualTo(PaymentOutboxStatus.FAILED);
        assertThat(item.getNextAttemptAt()).isEqualTo(scheduled);
        assertThat(item.getLastError()).isEqualTo("permanent failure");
        assertThat(item.getLeaseUntil()).isNull();
    }

    @Test
    void missingRowReportsItsIdForBothStatusUpdates() {
        var id = UUID.randomUUID();
        assertThatThrownBy(() -> service.markSent(id))
                .isInstanceOf(IllegalStateException.class).hasMessage("Outbox row disappeared: " + id);
        assertThatThrownBy(() -> service.markFailed(id, "failure", 3))
                .isInstanceOf(IllegalStateException.class).hasMessage("Outbox row disappeared: " + id);
    }

    private static PaymentOutbox row(int attempts) {
        var item = new PaymentOutbox();
        item.setId(UUID.randomUUID());
        item.setStatus(PaymentOutboxStatus.PROCESSING);
        item.setAttempts(attempts);
        item.setLeaseUntil(PaymentTestData.CREATED.plusSeconds(30));
        item.setNextAttemptAt(PaymentTestData.CREATED);
        item.setLastError("previous failure");
        return item;
    }
}
