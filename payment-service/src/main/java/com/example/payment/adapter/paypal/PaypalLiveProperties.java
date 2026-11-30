package com.example.payment.adapter.paypal;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;

@Getter
@Setter
@ConfigurationProperties(prefix = "paypal.live")
public class PaypalLiveProperties {
    private boolean enabled;
    private String clientId;
    private String clientSecret;
    private String webhookId;
    private String merchantId;
    /** No $1 default: Live USD price in cents must be explicitly configured (> 0). */
    private long amountCents = 0;
    private String frontendUrl = "http://localhost:3000";

    public boolean isAvailable() {
        return enabled && hasCredentials() && hasWebhookId() && amountCents > 0 && resultEndpoint() != null;
    }

    public boolean hasCredentials() {
        return notBlank(clientId) && notBlank(clientSecret);
    }

    public boolean hasWebhookId() {
        return notBlank(webhookId);
    }

    public boolean isWebhookReady() {
        return hasCredentials() && hasWebhookId();
    }

    /** Live checkout strictly requires an HTTPS origin with no path/query/userinfo. */
    public URI resultEndpoint() {
        if (frontendUrl == null) {
            return null;
        }
        try {
            URI origin = URI.create(frontendUrl.trim());
            String host = origin.getHost();
            if (host == null || origin.getRawUserInfo() != null || origin.getRawQuery() != null
                    || origin.getRawFragment() != null || origin.getPort() == 0 || origin.getPort() > 65_535
                    || !(origin.getRawPath().isEmpty() || "/".equals(origin.getRawPath()))) {
                return null;
            }
            if (!"https".equalsIgnoreCase(origin.getScheme())) {
                return null;
            }
            return origin.resolve("/payment/result");
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
