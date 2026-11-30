package com.example.payment.controller;

import com.example.payment.dto.payment.CreatePaymentRequest;
import com.example.payment.dto.payment.CreatePaymentResponse;
import com.example.payment.dto.payment.PaymentOrderResponse;
import com.example.payment.dto.payment.PaypalCaptureRequest;
import com.example.payment.dto.payment.PaypalOptionsResponse;
import com.example.payment.service.PaymentService;
import com.example.payment.util.UserContext;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments/paypal")
@RequiredArgsConstructor
public class PaypalPaymentController {
    private final PaymentService paymentService;

    @GetMapping("/options")
    public PaypalOptionsResponse options() {
        UserContext.getCurrentUserId();
        return paymentService.paypalOptions();
    }

    @PostMapping("/create")
    public ResponseEntity<CreatePaymentResponse> create(@Valid @RequestBody CreatePaymentRequest request) {
        var response = paymentService.createPaypal(UserContext.getCurrentUserId(), request.productCode());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/capture")
    public PaymentOrderResponse capture(@Valid @RequestBody PaypalCaptureRequest request) {
        return paymentService.capturePaypal(UserContext.getCurrentUserId(), request.orderId(), request.token());
    }
}
