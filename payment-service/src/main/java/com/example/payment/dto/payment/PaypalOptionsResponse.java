package com.example.payment.dto.payment;

/** PayPal checkout availability and server-owned price in US cents. */
public record PaypalOptionsResponse(boolean enabled, long amount, String currency, boolean testMode) {
}
