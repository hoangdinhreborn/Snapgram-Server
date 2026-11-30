package com.example.payment.adapter.paypal;

import java.util.Set;

/**
 * Strictly pinned PayPal environments. Live and Sandbox endpoints, approval hosts,
 * and entitlement behavior are never mixed.
 */
public enum PaypalMode {
    LIVE("https://api-m.paypal.com", Set.of("www.paypal.com", "paypal.com"), false),
    SANDBOX("https://api-m.sandbox.paypal.com", Set.of("www.sandbox.paypal.com", "sandbox.paypal.com"), true);

    private final String apiBaseUrl;
    private final Set<String> approvalHosts;
    private final boolean testMode;

    PaypalMode(String apiBaseUrl, Set<String> approvalHosts, boolean testMode) {
        this.apiBaseUrl = apiBaseUrl;
        this.approvalHosts = approvalHosts;
        this.testMode = testMode;
    }

    public String apiBaseUrl() {
        return apiBaseUrl;
    }

    public Set<String> approvalHosts() {
        return approvalHosts;
    }

    public boolean isTestMode() {
        return testMode;
    }

    /**
     * Fail-safe resolver for persisted orders: anything other than explicit LIVE
     * (including legacy null rows) is treated as SANDBOX and cannot grant real entitlements.
     */
    public static PaypalMode fromStored(String raw) {
        return "LIVE".equalsIgnoreCase(raw) ? LIVE : SANDBOX;
    }
}
