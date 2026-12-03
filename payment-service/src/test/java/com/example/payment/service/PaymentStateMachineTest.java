package com.example.payment.service;

import com.example.payment.entity.PaymentStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Map;
import java.util.Set;

import static com.example.payment.entity.PaymentStatus.*;
import static org.assertj.core.api.Assertions.*;

class PaymentStateMachineTest {
    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = Map.of(
            PENDING, Set.of(SUCCESS, FAILED, EXPIRED, CANCELLED),
            SUCCESS, Set.of(REFUNDED),
            EXPIRED, Set.of(SUCCESS),
            FAILED, Set.of(SUCCESS),
            CANCELLED, Set.of(SUCCESS),
            REFUNDED, Set.of());

    private final PaymentStateMachine machine = new PaymentStateMachine();

    @ParameterizedTest
    @EnumSource(PaymentStatus.class)
    void onlyDocumentedTransitionsAreAllowedFromEachState(PaymentStatus from) {
        for (PaymentStatus to : PaymentStatus.values()) {
            boolean allowed = ALLOWED.get(from).contains(to);
            assertThat(machine.canTransition(from, to)).as("%s -> %s", from, to).isEqualTo(allowed);
            if (allowed) {
                assertThatCode(() -> machine.checkTransition(from, to)).doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> machine.checkTransition(from, to))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage("Illegal payment transition: " + from + " -> " + to);
            }
        }
    }
}
