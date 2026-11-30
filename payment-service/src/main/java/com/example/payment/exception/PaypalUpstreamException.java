package com.example.payment.exception;

public class PaypalUpstreamException extends RuntimeException {
    public PaypalUpstreamException() {
        super("PayPal returned an unavailable or invalid response");
    }
}
