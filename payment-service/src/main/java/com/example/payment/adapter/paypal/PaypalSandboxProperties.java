package com.example.payment.adapter.paypal;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

@Getter
@Setter
@ConfigurationProperties(prefix = "paypal.sandbox")
public class PaypalSandboxProperties {
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");

    private boolean enabled;
    private String clientId;
    private String clientSecret;
    private String webhookId;
    private long amountCents = 100;
    private String frontendUrl = "http://localhost:3000";

    public boolean isAvailable() {
        return enabled && hasCredentials() && amountCents > 0 && resultEndpoint() != null;
    }

    public boolean hasCredentials() {
        return clientId != null && !clientId.isBlank()
                && clientSecret != null && !clientSecret.isBlank();
    }

    public boolean isWebhookReady() {
        return hasCredentials() && webhookId != null && !webhookId.isBlank();
    }

    public URI resultEndpoint() {
        if (frontendUrl == null) {
            return null;
        }
        try {
            URI origin = URI.create(frontendUrl);
            String host = origin.getHost();
            if (host == null || origin.getRawUserInfo() != null || origin.getRawQuery() != null
                    || origin.getRawFragment() != null || origin.getPort() == 0 || origin.getPort() > 65_535
                    || !(origin.getRawPath().isEmpty() || "/".equals(origin.getRawPath()))) {
                return null;
            }
            if (!"https".equalsIgnoreCase(origin.getScheme())
                    && !("http".equalsIgnoreCase(origin.getScheme())
                    && LOCAL_HOSTS.contains(host.toLowerCase(Locale.ROOT)))) {
                return null;
            }
            return origin.resolve("/payment/result");
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
