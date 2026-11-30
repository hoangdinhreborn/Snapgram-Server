package com.example.payment.adapter.paypal;

public record PaypalWebhookHeaders(
        String transmissionId,
        String transmissionTime,
        String certUrl,
        String authAlgo,
        String transmissionSig
) {
    public boolean isComplete() {
        return notBlank(transmissionId)
                && notBlank(transmissionTime)
                && notBlank(certUrl)
                && notBlank(authAlgo)
                && notBlank(transmissionSig);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
