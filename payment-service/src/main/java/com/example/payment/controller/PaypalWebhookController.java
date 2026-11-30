package com.example.payment.controller;

import com.example.payment.adapter.paypal.PaypalWebhookHeaders;
import com.example.payment.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Public PayPal Live REST Webhook endpoint (POST only through API Gateway).
 * Every request is verified via PayPal's verify-webhook-signature API and cross-checked
 * against PayPal's Orders/Refunds API before mutating any local order.
 */
@RestController
@RequestMapping("/api/payments/paypal")
@RequiredArgsConstructor
public class PaypalWebhookController {

    private final PaymentService paymentService;

    @PostMapping("/webhook")
    public ResponseEntity<Map<String, String>> webhook(
            @RequestBody(required = false) String rawBody,
            @RequestHeader(value = "PAYPAL-TRANSMISSION-ID", required = false) String transmissionId,
            @RequestHeader(value = "PAYPAL-TRANSMISSION-TIME", required = false) String transmissionTime,
            @RequestHeader(value = "PAYPAL-CERT-URL", required = false) String certUrl,
            @RequestHeader(value = "PAYPAL-AUTH-ALGO", required = false) String authAlgo,
            @RequestHeader(value = "PAYPAL-TRANSMISSION-SIG", required = false) String transmissionSig) {
        var headers = new PaypalWebhookHeaders(
                transmissionId, transmissionTime, certUrl, authAlgo, transmissionSig);
        paymentService.handlePaypalWebhook(rawBody, headers);
        return ResponseEntity.ok(Map.of("status", "ok"));
    }
}
