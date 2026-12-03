package com.example.payment.service;

import com.example.payment.dto.payment.PaymentCallbackResult;
import com.example.payment.entity.PaymentOrder;
import com.example.payment.entity.PaymentStatus;
import com.example.payment.exception.NotFoundException;
import com.example.payment.port.PaymentCatalog;
import com.example.payment.port.PaymentGateway;
import com.example.payment.port.PaymentGateway.IpnOutcome;
import com.example.payment.port.PaymentGateway.QueryCommand;
import com.example.payment.port.PaymentGateway.QueryResult;
import com.example.payment.port.PaymentGatewayRegistry;
import com.example.payment.repository.PaymentEventLogRepository;
import com.example.payment.repository.PaymentOrderRepository;
import com.example.payment.repository.PaymentOutboxRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static com.example.payment.service.PaymentTestData.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceSettlementTest {
    private static final String PROVIDER = "VNPAY";
    private static final Instant PAID_AT = CREATED.plusSeconds(120);
    private static final Map<String, String> CALLBACK = Map.of("fixture", "callback");
    private static final Map<String, String> ACK = Map.of("fixture", "ack");

    @Mock private PaymentOrderRepository orders;
    @Mock private PaymentEventLogRepository events;
    @Mock private PaymentOutboxRepository outbox;
    @Mock private PaymentCatalog catalog;
    @Mock private PaymentGatewayRegistry gateways;
    @Mock private PaymentGateway gateway;

    @Test
    void invalidSignatureRequestsRejectionWithoutReadingAnOrder() {
        stubCallback(PaymentCallbackResult.invalid("signature rejected"));
        expectAck(IpnOutcome.INVALID_SIGNATURE);

        assertThat(service().handleIpn(PROVIDER, CALLBACK)).isEqualTo(ACK);

        verifyNoInteractions(orders, events, outbox);
    }

    @Test
    void callbackForUnknownOrderReturnsNotFoundWithoutWriting() {
        stubCallback(callback(PRICE, "00"));
        expectAck(IpnOutcome.ORDER_NOT_FOUND);

        assertThat(service().handleIpn(PROVIDER, CALLBACK)).isEqualTo(ACK);

        verify(orders).findByOrderIdForUpdate(ORDER_ID);
        verifyNoWrites();
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 198999, 199001})
    void callbackWithMismatchedAmountLeavesOrderPending(long callbackAmount) {
        var order = lockedOrder(PaymentStatus.PENDING);
        stubCallback(callback(callbackAmount, "00"));
        expectAck(IpnOutcome.INVALID_AMOUNT);

        assertThat(service().handleIpn(PROVIDER, CALLBACK)).isEqualTo(ACK);

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(order.getCompletedEventId()).isNull();
        verifyNoWrites();
    }

    @Test
    void callbackForSuccessfulOrderAcknowledgesWithoutAnotherCompletion() {
        var order = lockedOrder(PaymentStatus.SUCCESS);
        order.setCompletedEventId("existing-event");
        stubCallback(callback(PRICE, "00"));
        expectAck(IpnOutcome.ALREADY_CONFIRMED);

        assertThat(service().handleIpn(PROVIDER, CALLBACK)).isEqualTo(ACK);

        assertThat(order.getCompletedEventId()).isEqualTo("existing-event");
        verifyNoWrites();
    }

    @Test
    void unsuccessfulCallbackRecordsFailureMetadataButDoesNotEnqueueCompletion() {
        var order = lockedOrder(PaymentStatus.PENDING);
        stubCallback(callback(PRICE, "24"));
        expectAck(IpnOutcome.HANDLED);

        assertThat(service().handleIpn(PROVIDER, CALLBACK)).isEqualTo(ACK);

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(order.getProviderResponseCode()).isEqualTo("24");
        assertThat(order.getProviderChannel()).isEqualTo("BANK");
        assertThat(order.getCompletedEventId()).isNull();
        verify(orders).save(order);
        verifyNoInteractions(events, outbox);
    }

    @Test
    void successfulPendingCallbackRecordsMetadataAndEnqueuesOnce() {
        var order = lockedOrder(PaymentStatus.PENDING);
        stubCallback(callback(PRICE, "00"));
        expectAck(IpnOutcome.HANDLED);
        String eventId = "vnpay:" + ORDER_ID + ":txn";
        when(events.insertIfAbsent(any(), eq(eventId), eq(ORDER_ID), eq(PROVIDER),
                eq("00"), eq("txn"), any())).thenReturn(1);

        assertThat(service().handleIpn(PROVIDER, CALLBACK)).isEqualTo(ACK);

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(order.getProviderPayDate()).isEqualTo(PAID_AT);
        assertThat(order.getProviderTransactionNo()).isEqualTo("txn");
        assertThat(order.getCompletedEventId()).isNotBlank();
        var writes = inOrder(orders, events, outbox);
        writes.verify(orders).save(order);
        writes.verify(events).insertIfAbsent(any(), eq(eventId), eq(ORDER_ID), eq(PROVIDER),
                eq("00"), eq("txn"), any());
        writes.verify(outbox).insertIfAbsent(any(), eq(ORDER_ID), eq(eventId), any());
    }

    @Test
    void refundedOrderCannotBeCompletedByLaterCallback() {
        var order = lockedOrder(PaymentStatus.REFUNDED);
        stubCallback(callback(PRICE, "00"));

        assertThatThrownBy(() -> service().handleIpn(PROVIDER, CALLBACK))
                .isInstanceOf(IllegalStateException.class).hasMessage("Illegal payment transition: REFUNDED -> SUCCESS");

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        verify(gateway, never()).ipnAck(any());
        verifyNoWrites();
    }

    @Test
    void returnPreviewOnlyVerifiesGatewayPayloadAndReturnsItsResult() {
        var result = callback(PRICE, "00");
        stubCallback(result);

        assertThat(service().previewReturn(PROVIDER, CALLBACK)).isSameAs(result);

        verify(gateway).verifyCallback(CALLBACK);
        verifyNoInteractions(orders, events, outbox);
    }

    @Test
    void reconcileMissingOrderDoesNotContactProvider() {
        assertThatThrownBy(() -> service().reconcile(ORDER_ID))
                .isInstanceOf(NotFoundException.class).hasMessage("Order not found");

        verify(orders).findByOrderIdForUpdate(ORDER_ID);
        verifyNoInteractions(gateways);
        verifyNoWrites();
    }

    @Test
    void reconcileSuccessfulOrderReturnsExistingStateWithoutContactingProvider() {
        lockedOrder(PaymentStatus.SUCCESS);

        assertThat(service().reconcile(ORDER_ID).status()).isEqualTo("SUCCESS");

        verifyNoInteractions(gateways);
        verifyNoWrites();
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class, names = {"CANCELLED", "REFUNDED"})
    void reconcileRejectsOrdersOutsideTheAllowedStatuses(PaymentStatus state) {
        var order = lockedOrder(state);

        assertThatThrownBy(() -> service().reconcile(ORDER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage("Order cannot be reconciled from status " + state);

        assertThat(order.getStatus()).isEqualTo(state);
        verifyNoInteractions(gateways);
        verifyNoWrites();
    }

    @Test
    void missingProviderTransactionDoesNotChangeOrder() {
        var order = lockedOrder(PaymentStatus.EXPIRED);
        stubQuery(order, new QueryResult(false, false, null, null, null, null, 0, "missing"));

        assertThatThrownBy(() -> service().reconcile(ORDER_ID))
                .isInstanceOf(NotFoundException.class).hasMessage("Transaction not found at VNPAY: missing");

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
        verifyNoWrites();
    }

    @Test
    void failedProviderTransactionDoesNotChangeOrder() {
        var order = lockedOrder(PaymentStatus.FAILED);
        stubQuery(order, new QueryResult(true, false, "24", "txn", null, null, PRICE, "declined"));

        assertThatThrownBy(() -> service().reconcile(ORDER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage("VNPAY reports transaction not successful: declined");

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.FAILED);
        verifyNoWrites();
    }

    @Test
    void providerAmountMismatchDoesNotChangeOrder() {
        var order = lockedOrder(PaymentStatus.PENDING);
        stubQuery(order, new QueryResult(true, true, "00", "txn", "BANK", PAID_AT, PRICE - 1, "paid"));

        assertThatThrownBy(() -> service().reconcile(ORDER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage("Amount mismatch from VNPAY");

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verifyNoWrites();
    }

    @Test
    void providerTimeoutPropagatesWithoutWrites() {
        var order = lockedOrder(PaymentStatus.PENDING);
        var failure = new IllegalStateException("provider timeout", new SocketTimeoutException("fixture timeout"));
        stubProvider();
        when(gateway.queryTransaction(commandFor(order))).thenThrow(failure);

        assertThatThrownBy(() -> service().reconcile(ORDER_ID)).isSameAs(failure);

        assertThat(order.getStatus()).isEqualTo(PaymentStatus.PENDING);
        verifyNoWrites();
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class, names = {"PENDING", "EXPIRED", "FAILED"})
    void reconciledPaymentPreservesExistingEventIdAndAcceptsMissingProviderTransactionNumber(PaymentStatus state) {
        var order = lockedOrder(state);
        order.setCompletedEventId("existing-event");
        stubQuery(order, new QueryResult(true, true, "00", null, "BANK", PAID_AT, PRICE, "paid"));
        String eventId = "vnpay:" + ORDER_ID + ":";
        when(events.insertIfAbsent(any(), eq(eventId), eq(ORDER_ID), eq(PROVIDER),
                eq("00"), isNull(), any())).thenReturn(1);

        var result = service().reconcile(ORDER_ID);

        assertThat(result.status()).isEqualTo("SUCCESS");
        assertThat(order.getCompletedEventId()).isEqualTo("existing-event");
        assertThat(order.getProviderTransactionNo()).isNull();
        assertThat(order.getProviderPayDate()).isEqualTo(PAID_AT);
        verify(outbox).insertIfAbsent(any(), eq(ORDER_ID), eq(eventId), any());
    }

    private PaymentOrder lockedOrder(PaymentStatus state) {
        var order = order(state);
        when(orders.findByOrderIdForUpdate(ORDER_ID)).thenReturn(Optional.of(order));
        return order;
    }

    private static PaymentCallbackResult callback(long amount, String code) {
        return PaymentCallbackResult.valid(ORDER_ID, amount, code, code, "txn", "BANK", PAID_AT);
    }

    private void stubCallback(PaymentCallbackResult result) {
        when(gateways.get(PROVIDER)).thenReturn(gateway);
        when(gateway.verifyCallback(CALLBACK)).thenReturn(result);
    }

    private void expectAck(IpnOutcome outcome) {
        when(gateway.ipnAck(outcome)).thenReturn(ACK);
    }

    private void stubProvider() {
        when(gateways.get(PROVIDER)).thenReturn(gateway);
        when(gateway.provider()).thenReturn(PROVIDER);
    }

    private void stubQuery(PaymentOrder order, QueryResult result) {
        stubProvider();
        when(gateway.queryTransaction(commandFor(order))).thenReturn(result);
    }

    private static QueryCommand commandFor(PaymentOrder order) {
        return new QueryCommand(order.getOrderId(), order.getOrderInfo(), order.getCreatedAt());
    }

    private void verifyNoWrites() {
        verify(orders, never()).save(any());
        verifyNoInteractions(events, outbox);
    }

    private PaymentService service() {
        return new PaymentService(orders, events, outbox, catalog, gateways, new PaymentStateMachine());
    }
}
