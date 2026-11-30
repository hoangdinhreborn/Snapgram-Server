package com.example.payment.dto.payment;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record PaypalCaptureRequest(
        @NotBlank @Pattern(regexp = "[a-f0-9]{32}") String orderId,
        @NotBlank @Pattern(regexp = "[A-Z0-9]{1,64}") String token
) {
}
