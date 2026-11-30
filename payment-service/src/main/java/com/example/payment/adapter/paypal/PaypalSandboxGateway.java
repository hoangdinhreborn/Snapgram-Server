package com.example.payment.adapter.paypal;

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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

@Component
public class PaypalSandboxGateway {
    public static final String PROVIDER = "PAYPAL";
    public static final String CURRENCY = "USD";
    private static final String API = "https://api-m.sandbox.paypal.com";
    private static final String ORDERS = API + "/v2/checkout/orders";
    private static final Set<String> APPROVAL_HOSTS = Set.of("www.sandbox.paypal.com", "sandbox.paypal.com");
    private static final Pattern PROVIDER_ID = Pattern.compile("[A-Z0-9]{1,64}");
    private static final Pattern LOCAL_ID = Pattern.compile("[a-f0-9]{32}");
    private static final Pattern MONEY = Pattern.compile("[0-9]+(?:\\.[0-9]{1,2})?");

    private final PaypalSandboxProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient client;

    @Autowired
    public PaypalSandboxGateway(PaypalSandboxProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, buildClient());
    }

    public PaypalSandboxGateway(PaypalSandboxProperties properties, ObjectMapper objectMapper, RestClient client) {
        this.properties = properties;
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

    public boolean isAvailable() {
        return properties.isAvailable();
    }

    public long amountCents() {
        return properties.getAmountCents();
    }

    public CreatedOrder create(String orderId, long cents) {
        requireAvailable();
        if (!LOCAL_ID.matcher(orderId).matches()) {
            throw new IllegalArgumentException("Invalid local payment order ID");
        }
        String returnUrl = properties.resultEndpoint() + "?provider=PAYPAL&orderId=" + orderId;
        var experience = Map.of("return_url", returnUrl, "cancel_url", returnUrl + "&cancelled=1",
                "user_action", "PAY_NOW", "shipping_preference", "NO_SHIPPING");
        var amount = Map.of("currency_code", CURRENCY,
                "value", BigDecimal.valueOf(cents, 2).toPlainString());
        var body = Map.of("intent", "CAPTURE",
                "purchase_units", List.of(Map.of("reference_id", orderId, "amount", amount)),
                "payment_source", Map.of("paypal", Map.of("experience_context", experience)));
        String accessToken = accessToken();
        JsonNode order;
        try {
            order = read(() -> client.post().uri(ORDERS)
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
                if (!isSafeApprovalUrl(href, id)) {
                    throw new PaypalUpstreamException();
                }
                return new CreatedOrder(id, href);
            }
        }
        throw new PaypalUpstreamException();
    }

    public Optional<CompletedCapture> capture(String providerOrderId, String localOrderId, long cents) {
        requireAvailable();
        String orderUrl = orderUrl(providerOrderId);
        String accessToken = accessToken();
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
                order = fetchOrder(orderUrl, accessToken);
            } else if (ex.getStatusCode().is5xxServerError()) {
                return recoverCapture(orderUrl, accessToken, providerOrderId, localOrderId, cents);
            } else if (hasIssue(ex, "ORDER_NOT_APPROVED")) {
                throw new IllegalStateException("PayPal Sandbox order has not been approved");
            } else {
                throw new PaypalUpstreamException();
            }
        } catch (PaypalUpstreamException ex) {
            // A timeout or unusable response does not prove that PayPal didn't capture the order.
            return recoverCapture(orderUrl, accessToken, providerOrderId, localOrderId, cents);
        }
        return completedCapture(order, providerOrderId, localOrderId, cents);
    }

    private Optional<CompletedCapture> recoverCapture(String orderUrl, String accessToken, String providerOrderId,
                                                       String localOrderId, long cents) {
        try {
            var capture = completedCapture(fetchOrder(orderUrl, accessToken), providerOrderId, localOrderId, cents);
            if (capture.isPresent()) {
                return capture;
            }
        } catch (NotFoundException ignored) {
            // We could not confirm the ambiguous capture; fail safely and allow a later retry.
        }
        throw new PaypalUpstreamException();
    }

    public Optional<CompletedCapture> query(String providerOrderId, String localOrderId, long cents) {
        requireAvailable();
        return completedCapture(fetchOrder(orderUrl(providerOrderId), accessToken()), providerOrderId,
                localOrderId, cents);
    }

    private JsonNode fetchOrder(String orderUrl, String accessToken) {
        try {
            return read(() -> client.get().uri(orderUrl).headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().body(String.class));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new NotFoundException("Order not found at PayPal Sandbox");
            }
            throw new PaypalUpstreamException();
        }
    }

    private String accessToken() {
        JsonNode response;
        try {
            response = read(() -> client.post().uri(API + "/v1/oauth2/token")
                    .headers(headers -> headers.setBasicAuth(properties.getClientId(), properties.getClientSecret()))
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

    private Optional<CompletedCapture> completedCapture(JsonNode order, String providerOrderId,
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
        JsonNode units = order.path("purchase_units");
        if (!units.isArray() || units.size() != 1 || !localOrderId.equals(units.get(0).path("reference_id").asText())) {
            throw new PaypalUpstreamException();
        }
        JsonNode captures = units.get(0).path("payments").path("captures");
        if (!captures.isArray() || captures.size() != 1) {
            throw new PaypalUpstreamException();
        }
        JsonNode capture = captures.get(0);
        if (!"COMPLETED".equals(capture.path("status").asText())) {
            return Optional.empty();
        }
        String captureId = capture.path("id").asText();
        JsonNode amount = capture.path("amount");
        String value = amount.path("value").asText();
        if (!isProviderId(captureId) || !CURRENCY.equals(amount.path("currency_code").asText())
                || !MONEY.matcher(value).matches()
                || BigDecimal.valueOf(cents, 2).compareTo(new BigDecimal(value)) != 0) {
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

    private void requireAvailable() {
        if (!isAvailable()) {
            throw new IllegalStateException("PayPal Sandbox is not enabled or configured");
        }
    }

    private static String orderUrl(String id) {
        if (!isProviderId(id)) {
            throw new IllegalStateException("Invalid PayPal Sandbox order ID");
        }
        return ORDERS + "/" + id;
    }

    private static boolean isProviderId(String id) {
        return id != null && PROVIDER_ID.matcher(id).matches();
    }

    private static boolean isSafeApprovalUrl(String href, String id) {
        try {
            URI url = URI.create(href);
            String host = url.getHost();
            String query = url.getRawQuery();
            String expected = "token=" + id;
            return "https".equalsIgnoreCase(url.getScheme()) && host != null
                    && APPROVAL_HOSTS.stream().anyMatch(host::equalsIgnoreCase)
                    && url.getRawUserInfo() == null && url.getRawFragment() == null
                    && (url.getPort() == -1 || url.getPort() == 443)
                    && "/checkoutnow".equals(url.getRawPath())
                    && (expected.equals(query) || (expected + "&useraction=commit").equals(query)
                    || ("useraction=commit&" + expected).equals(query));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public record CreatedOrder(String providerOrderId, String approvalUrl) {
    }

    public record CompletedCapture(String transactionId, Instant payDate) {
    }
}
