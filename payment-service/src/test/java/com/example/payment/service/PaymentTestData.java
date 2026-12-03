package com.example.payment.service;

import com.example.payment.entity.PaymentOrder;
import com.example.payment.entity.PaymentStatus;

import java.time.Instant;
import java.util.UUID;

final class PaymentTestData {
    static final String ORDER_ID = "order-under-test";
    static final String PRODUCT = "BLUE_TICK";
    static final long PRICE = 199_000L;
    static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID VISITOR = UUID.fromString("00000000-0000-0000-0000-000000000002");
    static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");

    private PaymentTestData() {
    }

    static PaymentOrder order(PaymentStatus status) {
        var order = new PaymentOrder();
        order.setId(UUID.fromString("00000000-0000-0000-0000-000000000003"));
        order.setOrderId(ORDER_ID);
        order.setUserId(OWNER);
        order.setProductCode(PRODUCT);
        order.setProvider("VNPAY");
        order.setCurrency("VND");
        order.setAmount(PRICE);
        order.setOrderInfo("Payment for " + PRODUCT);
        order.setStatus(status);
        order.setCreatedAt(CREATED);
        order.setExpiredAt(CREATED.plusSeconds(900));
        return order;
    }
}
