package com.example.payment.adapter.paypal;

import com.example.payment.dto.payment.PaypalOptionsResponse;
import com.example.payment.exception.InvalidWebhookSignatureException;
import com.example.payment.exception.NotFoundException;
import com.example.payment.exception.PaypalUpstreamException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class PaypalGateway {
    public static final String PROVIDER = "PAYPAL";
    public static final String CURRENCY = "USD";
    private static final Pattern PROVIDER_ID = Pattern.compile("[A-Z0-9]{1,64}");
    private static final Pattern LOCAL_ID = Pattern.compile("[a-f0-9]{32}");
    private static final Pattern MONEY = Pattern.compile("[0-9]+(?:\\.[0-9]{1,2})?");
    private static final Pattern CAPTURE_LINK = Pattern.compile("/v2/payments/captures/([A-Z0-9]{1,64})(?:\\?.*)?$");

    private final PaypalLiveProperties live;
    private final PaypalSandboxProperties sandbox;
    private final ObjectMapper objectMapper;
    private final RestClient client;

    @Autowired
    public PaypalGateway(PaypalLiveProperties live, PaypalSandboxProperties sandbox, ObjectMapper objectMapper) {
        this(live, sandbox, objectMapper, buildClient());
    }

    public PaypalGateway(PaypalLiveProperties live, PaypalSandboxProperties sandbox,
                         ObjectMapper objectMapper, RestClient client) {
        this.live = live;
        this.sandbox = sandbox;
        this.objectMapper = objectMapper;
        this.client = client;
    }

    private static RestClient buildClient() {
        var http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(factory)
                .defaultStatusHandler(HttpStatusCode::is3xxRedirection, (request, response) -> {
                    throw new PaypalUpstreamException();
                }).build();
    }

    /** Live takes priority when enabled and fully configured; otherwise falls back to Sandbox if enabled. */
    public Optional<PaypalMode> activeMode() {
        if (live.isAvailable()) {
            return Optional.of(PaypalMode.LIVE);
        }
        if (sandbox.isAvailable()) {
            return Optional.of(PaypalMode.SANDBOX);
        }
        return Optional.empty();
    }

    public PaypalOptionsResponse options() {
        return activeMode()
                .map(mode -> new PaypalOptionsResponse(true, amountCents(mode), CURRENCY, mode.isTestMode()))
                .orElseGet(() -> new PaypalOptionsResponse(false, 0L, CURRENCY, false));
    }

    public boolean isAvailable(PaypalMode mode) {
        return mode == PaypalMode.LIVE ? live.isAvailable() : sandbox.isAvailable();
    }

    public long amountCents(PaypalMode mode) {
        return mode == PaypalMode.LIVE ? live.getAmountCents() : sandbox.getAmountCents();
    }

    public boolean isLiveWebhookReady() {
        return live.isWebhookReady();
    }

    public Optional<PaypalMode> webhookMode() {
        if (live.isEnabled() && live.isWebhookReady()) {
            return Optional.of(PaypalMode.LIVE);
        }
        if (sandbox.isEnabled() && sandbox.isWebhookReady()) {
            return Optional.of(PaypalMode.SANDBOX);
        }
        if (live.isWebhookReady()) {
            return Optional.of(PaypalMode.LIVE);
        }
        if (sandbox.isWebhookReady()) {
            return Optional.of(PaypalMode.SANDBOX);
        }
        return Optional.empty();
    }

    public CreatedOrder create(PaypalMode mode, String orderId, long cents) {
        requireAvailable(mode);
        if (!LOCAL_ID.matcher(orderId).matches()) {
            throw new IllegalArgumentException("Invalid local payment order ID");
        }
        if (cents <= 0) {
            throw new IllegalArgumentException("Invalid PayPal amount");
        }
        URI endpoint = resultEndpoint(mode);
        String returnUrl = endpoint + "?provider=PAYPAL&orderId=" + orderId;
        var experience = Map.of("return_url", returnUrl, "cancel_url", returnUrl + "&cancelled=1",
                "user_action", "PAY_NOW", "shipping_preference", "NO_SHIPPING");
        var amount = Map.of("currency_code", CURRENCY,
                "value", BigDecimal.valueOf(cents, 2).toPlainString());
        var unit = new LinkedHashMap<String, Object>();
        unit.put("reference_id", orderId);
        unit.put("custom_id", orderId);
        unit.put("amount", amount);
        var body = Map.of("intent", "CAPTURE",
                "purchase_units", List.of(unit),
                "payment_source", Map.of("paypal", Map.of("experience_context", experience)));
        String accessToken = accessToken(mode);
        JsonNode order;
        try {
            order = read(() -> client.post().uri(ordersUrl(mode))
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .header("PayPal-Request-Id", orderId)
                    .body(body).retrieve().body(String.class));
        } catch (RestClientResponseException ex) {
            throw new PaypalUpstreamException();
        }
        String id = order.path("id").asText();
        if (!isProviderId(id)) {
            throw new PaypalUpstreamException();
        }
        for (JsonNode link : order.path("links")) {
            String relation = link.path("rel").asText();
            if ("approve".equals(relation) || "payer-action".equals(relation)) {
                String href = link.path("href").asText();
                if (!isSafeApprovalUrl(mode, href, id)) {
                    throw new PaypalUpstreamException();
                }
                return new CreatedOrder(id, href);
            }
        }
        throw new PaypalUpstreamException();
    }

    public Optional<CompletedCapture> capture(PaypalMode mode, String providerOrderId, String localOrderId, long cents) {
        requireCredentials(mode);
        String orderUrl = orderUrl(mode, providerOrderId);
        String accessToken = accessToken(mode);
        JsonNode order;
        try {
            order = read(() -> client.post().uri(orderUrl + "/capture")
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(headers -> headers.setBearerAuth(accessToken))
                    .header("PayPal-Request-Id", "cap-" + localOrderId)
                    .header("Prefer", "return=representation")
                    .body(Map.of()).retrieve().body(String.class));
        } catch (RestClientResponseException ex) {
            if (hasIssue(ex, "ORDER_ALREADY_CAPTURED")) {
                order = fetchOrder(mode, orderUrl, accessToken);
            } else if (ex.getStatusCode().is5xxServerError()) {
                return recoverCapture(mode, orderUrl, accessToken, providerOrderId, localOrderId, cents);
            } else if (hasIssue(ex, "ORDER_NOT_APPROVED")) {
                throw new IllegalStateException("PayPal order has not been approved");
            } else {
                throw new PaypalUpstreamException();
            }
        } catch (PaypalUpstreamException ex) {
            // A timeout or unusable response does not prove that PayPal didn't capture the order.
            return recoverCapture(mode, orderUrl, accessToken, providerOrderId, localOrderId, cents);
        }
        return completedCapture(mode, order, providerOrderId, localOrderId, cents);
    }

    private Optional<CompletedCapture> recoverCapture(PaypalMode mode, String orderUrl, String accessToken,
                                                      String providerOrderId, String localOrderId, long cents) {
        try {
            var capture = completedCapture(mode, fetchOrder(mode, orderUrl, accessToken),
                    providerOrderId, localOrderId, cents);
            if (capture.isPresent()) {
                return capture;
            }
        } catch (NotFoundException ignored) {
            // We could not confirm the ambiguous capture; fail safely and allow a later retry.
        }
        throw new PaypalUpstreamException();
    }

    public Optional<CompletedCapture> query(PaypalMode mode, String providerOrderId, String localOrderId, long cents) {
        requireCredentials(mode);
        return completedCapture(mode, fetchOrder(mode, orderUrl(mode, providerOrderId), accessToken(mode)),
                providerOrderId, localOrderId, cents);
    }

    public JsonNode parseWebhookEvent(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw new InvalidWebhookSignatureException("Empty PayPal webhook body");
        }
        try {
            JsonNode json = objectMapper.readTree(rawBody);
            if (json == null || !json.isObject()) {
                throw new InvalidWebhookSignatureException("PayPal webhook body must be a JSON object");
            }
            return json;
        } catch (JsonProcessingException ex) {
            throw new InvalidWebhookSignatureException("Malformed PayPal webhook JSON");
        }
    }

    /**
     * Verifies a PayPal REST webhook signature via PayPal's verify-webhook-signature API
     * for the given strictly isolated mode (LIVE or SANDBOX).
     */
    public void verifyWebhookSignature(PaypalMode mode, PaypalWebhookHeaders headers, JsonNode webhookEvent) {
        String webhookId = mode == PaypalMode.LIVE ? live.getWebhookId() : sandbox.getWebhookId();
        boolean ready = mode == PaypalMode.LIVE ? live.isWebhookReady() : sandbox.isWebhookReady();
        if (!ready) {
            throw new PaypalUpstreamException();
        }
        if (headers == null || !headers.isComplete() || webhookEvent == null || !webhookEvent.isObject()
                || !isSafeCertUrl(headers.certUrl())) {
            throw new InvalidWebhookSignatureException("Invalid or missing PayPal webhook headers");
        }
        String accessToken = accessToken(mode);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("transmission_id", headers.transmissionId().trim());
        body.put("transmission_time", headers.transmissionTime().trim());
        body.put("cert_url", headers.certUrl().trim());
        body.put("auth_algo", headers.authAlgo().trim());
        body.put("transmission_sig", headers.transmissionSig().trim());
        body.put("webhook_id", webhookId.trim());
        body.put("webhook_event", webhookEvent);

        JsonNode verification;
        try {
            verification = read(() -> client.post()
                    .uri(mode.apiBaseUrl() + "/v1/notifications/verify-webhook-signature")
                    .contentType(MediaType.APPLICATION_JSON)
                    .headers(h -> h.setBearerAuth(accessToken))
                    .body(body).retrieve().body(String.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().is4xxClientError()) {
                throw new InvalidWebhookSignatureException("PayPal rejected webhook signature payload");
            }
            throw new PaypalUpstreamException();
        }
        if (!"SUCCESS".equals(verification.path("verification_status").asText())) {
            throw new InvalidWebhookSignatureException("PayPal webhook signature verification failed");
        }
    }

    /**
     * Verifies a PayPal refund directly against PayPal's Refunds and Orders APIs for the given mode.
     * Distinguishes full refund vs partial refund without trusting the incoming webhook body alone.
     */
    public VerifiedRefund verifyRefund(PaypalMode mode, String refundId, String expectedCaptureId,
                                       String providerOrderId, String localOrderId, long orderAmountCents) {
        requireCredentials(mode);
        if (!isProviderId(refundId)) {
            throw new PaypalUpstreamException();
        }
        String accessToken = accessToken(mode);
        JsonNode refund = fetchJson(mode.apiBaseUrl() + "/v2/payments/refunds/" + refundId, accessToken);
        if (!refundId.equals(refund.path("id").asText())
                || !"COMPLETED".equals(refund.path("status").asText())) {
            throw new PaypalUpstreamException();
        }
        long refundCents = parseUsdCents(refund.path("amount"));
        if (refundCents <= 0) {
            throw new PaypalUpstreamException();
        }

        String linkedCaptureId = extractCaptureIdFromLinks(refund.path("links"));
        if (expectedCaptureId != null && linkedCaptureId != null && !expectedCaptureId.equals(linkedCaptureId)) {
            throw new PaypalUpstreamException();
        }
        String resolvedCaptureId = linkedCaptureId != null ? linkedCaptureId : expectedCaptureId;

        JsonNode order = fetchOrder(mode, orderUrl(mode, providerOrderId), accessToken);
        JsonNode unit = verifyOrderOwnershipAndMerchant(mode, order, providerOrderId, localOrderId);
        JsonNode capture = singleCapture(unit);
        String actualCaptureId = capture.path("id").asText();
        if (!isProviderId(actualCaptureId)
                || (resolvedCaptureId != null && !resolvedCaptureId.equals(actualCaptureId))) {
            throw new PaypalUpstreamException();
        }
        if (parseUsdCents(capture.path("amount")) != orderAmountCents) {
            throw new PaypalUpstreamException();
        }

        String captureStatus = capture.path("status").asText();
        long totalRefundedCents = sumCompletedRefunds(unit.path("payments").path("refunds"));
        boolean fullRefund = "REFUNDED".equals(captureStatus)
                || refundCents >= orderAmountCents
                || totalRefundedCents >= orderAmountCents;
        return new VerifiedRefund(refundId, actualCaptureId, refundCents, fullRefund);
    }

    /**
     * Verifies a PayPal capture reversal directly against PayPal's Orders API for the given mode.
     */
    public VerifiedReversal verifyReversal(PaypalMode mode, String expectedCaptureId, String providerOrderId,
                                           String localOrderId, long orderAmountCents) {
        requireCredentials(mode);
        String accessToken = accessToken(mode);
        JsonNode order = fetchOrder(mode, orderUrl(mode, providerOrderId), accessToken);
        JsonNode unit = verifyOrderOwnershipAndMerchant(mode, order, providerOrderId, localOrderId);
        JsonNode capture = singleCapture(unit);
        String actualCaptureId = capture.path("id").asText();
        if (!isProviderId(actualCaptureId)
                || (expectedCaptureId != null && !expectedCaptureId.equals(actualCaptureId))) {
            throw new PaypalUpstreamException();
        }
        if (parseUsdCents(capture.path("amount")) != orderAmountCents) {
            throw new PaypalUpstreamException();
        }
        String captureStatus = capture.path("status").asText();
        if (!Set.of("REFUNDED", "REVERSED", "DECLINED").contains(captureStatus)) {
            throw new PaypalUpstreamException();
        }
        return new VerifiedReversal(actualCaptureId);
    }

    private JsonNode fetchOrder(PaypalMode mode, String orderUrl, String accessToken) {
        return fetchJson(orderUrl, accessToken);
    }

    private JsonNode fetchJson(String url, String accessToken) {
        try {
            return read(() -> client.get().uri(url).headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().body(String.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new NotFoundException("Resource not found at PayPal");
            }
            throw new PaypalUpstreamException();
        }
    }

    private String accessToken(PaypalMode mode) {
        String clientId = mode == PaypalMode.LIVE ? live.getClientId() : sandbox.getClientId();
        String clientSecret = mode == PaypalMode.LIVE ? live.getClientSecret() : sandbox.getClientSecret();
        JsonNode response;
        try {
            response = read(() -> client.post().uri(mode.apiBaseUrl() + "/v1/oauth2/token")
                    .headers(headers -> headers.setBasicAuth(clientId, clientSecret))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body("grant_type=client_credentials").retrieve().body(String.class));
        } catch (RestClientResponseException ex) {
            throw new PaypalUpstreamException();
        }
        String token = response.path("access_token").asText();
        if (token.isBlank() || !"Bearer".equalsIgnoreCase(response.path("token_type").asText())) {
            throw new PaypalUpstreamException();
        }
        return token;
    }

    private Optional<CompletedCapture> completedCapture(PaypalMode mode, JsonNode order, String providerOrderId,
                                                        String localOrderId, long cents) {
        if (!providerOrderId.equals(order.path("id").asText())) {
            throw new PaypalUpstreamException();
        }
        String status = order.path("status").asText();
        if (!"COMPLETED".equals(status)) {
            if (!Set.of("CREATED", "SAVED", "APPROVED", "PAYER_ACTION_REQUIRED", "VOIDED").contains(status)) {
                throw new PaypalUpstreamException();
            }
            return Optional.empty();
        }
        JsonNode unit = verifyOrderOwnershipAndMerchant(mode, order, providerOrderId, localOrderId);
        JsonNode capture = singleCapture(unit);
        if (!"COMPLETED".equals(capture.path("status").asText())) {
            return Optional.empty();
        }
        String captureId = capture.path("id").asText();
        if (!isProviderId(captureId) || parseUsdCents(capture.path("amount")) != cents) {
            throw new PaypalUpstreamException();
        }
        Instant payDate = null;
        if (capture.hasNonNull("create_time")) {
            try {
                payDate = Instant.parse(capture.path("create_time").asText());
            } catch (DateTimeParseException ex) {
                throw new PaypalUpstreamException();
            }
        }
        return Optional.of(new CompletedCapture(captureId, payDate));
    }

    private JsonNode verifyOrderOwnershipAndMerchant(PaypalMode mode, JsonNode order,
                                                     String providerOrderId, String localOrderId) {
        if (!providerOrderId.equals(order.path("id").asText())) {
            throw new PaypalUpstreamException();
        }
        JsonNode units = order.path("purchase_units");
        if (!units.isArray() || units.size() != 1) {
            throw new PaypalUpstreamException();
        }
        JsonNode unit = units.get(0);
        if (!localOrderId.equals(unit.path("reference_id").asText())) {
            throw new PaypalUpstreamException();
        }
        if (mode == PaypalMode.LIVE && live.getMerchantId() != null && !live.getMerchantId().isBlank()) {
            String payeeMerchantId = unit.path("payee").path("merchant_id").asText();
            if (!live.getMerchantId().trim().equals(payeeMerchantId)) {
                throw new PaypalUpstreamException();
            }
        }
        return unit;
    }

    private static JsonNode singleCapture(JsonNode unit) {
        JsonNode captures = unit.path("payments").path("captures");
        if (!captures.isArray() || captures.size() != 1) {
            throw new PaypalUpstreamException();
        }
        return captures.get(0);
    }

    private static long parseUsdCents(JsonNode amount) {
        String currency = amount.path("currency_code").asText();
        String value = amount.path("value").asText();
        if (!CURRENCY.equals(currency) || !MONEY.matcher(value).matches()) {
            throw new PaypalUpstreamException();
        }
        return new BigDecimal(value).movePointRight(2).longValueExact();
    }

    private static long sumCompletedRefunds(JsonNode refunds) {
        if (!refunds.isArray()) {
            return 0L;
        }
        long sum = 0L;
        for (JsonNode refund : refunds) {
            if ("COMPLETED".equals(refund.path("status").asText())) {
                sum += parseUsdCents(refund.path("amount"));
            }
        }
        return sum;
    }

    public static String extractCaptureIdFromLinks(JsonNode links) {
        if (links == null || !links.isArray()) {
            return null;
        }
        for (JsonNode link : links) {
            if ("up".equalsIgnoreCase(link.path("rel").asText())) {
                Matcher matcher = CAPTURE_LINK.matcher(link.path("href").asText());
                if (matcher.find()) {
                    return matcher.group(1);
                }
            }
        }
        return null;
    }

    private JsonNode read(Supplier<String> response) {
        try {
            String body = response.get();
            if (body == null) {
                throw new PaypalUpstreamException();
            }
            JsonNode json = objectMapper.readTree(body);
            if (json == null || !json.isObject()) {
                throw new PaypalUpstreamException();
            }
            return json;
        } catch (RestClientResponseException ex) {
            throw ex;
        } catch (RestClientException | JsonProcessingException ex) {
            throw new PaypalUpstreamException();
        }
    }

    private boolean hasIssue(RestClientResponseException ex, String issue) {
        if (!HttpStatusCode.valueOf(422).equals(ex.getStatusCode())) {
            return false;
        }
        try {
            JsonNode body = objectMapper.readTree(ex.getResponseBodyAsString());
            if (body != null) {
                for (JsonNode detail : body.path("details")) {
                    if (issue.equals(detail.path("issue").asText())) {
                        return true;
                    }
                }
            }
        } catch (JsonProcessingException ignored) {
            // An unrecognized upstream body must not be forwarded to callers.
        }
        return false;
    }

    private void requireAvailable(PaypalMode mode) {
        if (!isAvailable(mode)) {
            throw new IllegalStateException("PayPal " + mode + " is not enabled or configured");
        }
    }

    private void requireCredentials(PaypalMode mode) {
        boolean ok = mode == PaypalMode.LIVE ? live.hasCredentials() : sandbox.hasCredentials();
        if (!ok) {
            throw new IllegalStateException("PayPal " + mode + " credentials are not configured");
        }
    }

    private URI resultEndpoint(PaypalMode mode) {
        return mode == PaypalMode.LIVE ? live.resultEndpoint() : sandbox.resultEndpoint();
    }

    private static String ordersUrl(PaypalMode mode) {
        return mode.apiBaseUrl() + "/v2/checkout/orders";
    }

    private static String orderUrl(PaypalMode mode, String id) {
        if (!isProviderId(id)) {
            throw new IllegalStateException("Invalid PayPal order ID");
        }
        return ordersUrl(mode) + "/" + id;
    }

    public static boolean isProviderId(String id) {
        return id != null && PROVIDER_ID.matcher(id).matches();
    }

    private static boolean isSafeApprovalUrl(PaypalMode mode, String href, String id) {
        try {
            URI url = URI.create(href);
            String host = url.getHost();
            String query = url.getRawQuery();
            String expected = "token=" + id;
            return "https".equalsIgnoreCase(url.getScheme()) && host != null
                    && mode.approvalHosts().stream().anyMatch(host::equalsIgnoreCase)
                    && url.getRawUserInfo() == null && url.getRawFragment() == null
                    && (url.getPort() == -1 || url.getPort() == 443)
                    && "/checkoutnow".equals(url.getRawPath())
                    && (expected.equals(query) || (expected + "&useraction=commit").equals(query)
                    || ("useraction=commit&" + expected).equals(query));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isSafeCertUrl(String certUrl) {
        try {
            URI uri = URI.create(certUrl.trim());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            return "paypal.com".equals(lower) || lower.endsWith(".paypal.com");
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public record CreatedOrder(String providerOrderId, String approvalUrl) {
    }

    public record CompletedCapture(String transactionId, Instant payDate) {
    }

    public record VerifiedRefund(String refundId, String captureId, long refundCents, boolean fullRefund) {
    }

    public record VerifiedReversal(String captureId) {
    }
}
