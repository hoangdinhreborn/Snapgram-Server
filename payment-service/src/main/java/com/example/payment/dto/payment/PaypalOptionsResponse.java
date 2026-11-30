package com.example.payment.dto.payment;

/** The Sandbox amount is expressed in US cents. */
public record PaypalOptionsResponse(boolean enabled, long amount, String currency) {
}
