package com.example.payment;

import com.example.payment.adapter.paypal.PaypalGateway;
import com.example.payment.adapter.paypal.PaypalLiveProperties;
import com.example.payment.adapter.paypal.PaypalSandboxProperties;
import com.example.payment.controller.AdminPaymentController;
import com.example.payment.controller.PaypalPaymentController;
import com.example.payment.entity.PaymentOrder;
import com.example.payment.entity.PaymentStatus;
import com.example.payment.exception.GlobalExceptionHandler;
import com.example.payment.exception.NotFoundException;
import com.example.payment.exception.PaypalUpstreamException;
import com.example.payment.repository.PaymentEventLogRepository;
import com.example.payment.repository.PaymentOrderRepository;
import com.example.payment.repository.PaymentOutboxRepository;
import com.example.payment.service.ConfigPaymentCatalog;
import com.example.payment.service.PaymentService;
import com.example.payment.service.PaymentStateMachine;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PaypalSandboxPaymentTest {
    private static final String API = "https://api-m.sandbox.paypal.com";
    private static final String ORDERS = API + "/v2/checkout/orders";
    private static final String LOCAL_ID = "0123456789abcdef0123456789abcdef";
    private static final String PAYPAL_ID = "8AB12345678901234";
    private static final String CAPTURE_ID = "9CD12345678901234";
    private static final String ORDER_URL = ORDERS + "/" + PAYPAL_ID;
    private static final String URL = "/api/payments/paypal";
    private static final String APPROVAL = "https://www.sandbox.paypal.com/checkoutnow?token=" + PAYPAL_ID;
    private static final UUID OWNER = UUID.randomUUID();

    private final PaypalLiveProperties liveConfig = new PaypalLiveProperties();
    private final PaypalSandboxProperties config = new PaypalSandboxProperties();
    private final PaymentOrderRepository orders = mock(PaymentOrderRepository.class);
    private final PaymentEventLogRepository events = mock(PaymentEventLogRepository.class);
    private final PaymentOutboxRepository outbox = mock(PaymentOutboxRepository.class);
    private MockRestServiceServer server;
    private PaypalGateway gateway;
    private PaymentService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var client = RestClient.builder();
        server = MockRestServiceServer.bindTo(client).build();
        liveConfig.setEnabled(false);
        config.setEnabled(true);
        config.setClientId("sandbox-client");
        config.setClientSecret("sandbox-secret");
        config.setFrontendUrl("https://app.example.test:8443/");
        gateway = new PaypalGateway(liveConfig, config, new ObjectMapper(), client.build());
        service = new PaymentService(orders, events, outbox, new ConfigPaymentCatalog(), null,
                new PaymentStateMachine(), gateway);
        ReflectionTestUtils.setField(service, "pendingTimeoutMinutes", 15L);
        mvc = MockMvcBuilders.standaloneSetup(new PaypalPaymentController(service), new AdminPaymentController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void verifyTransport() {
        server.verify();
    }

    @Test
    void optionsAreAuthenticatedAndDefaultToOneDollar() throws Exception {
        mvc.perform(get(URL + "/options")).andExpect(status().isUnauthorized());
        mvc.perform(get(URL + "/options").header("X-User-Id", OWNER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.amount").value(100)).andExpect(jsonPath("$.currency").value("USD"));
        config.setClientSecret("");
        mvc.perform(get(URL + "/options").header("X-User-Id", OWNER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(post(URL + "/create").header("X-User-Id", OWNER)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"productCode\":\"BLUE_TICK\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(orders);
    }

    @Test
    void createUsesPinnedOauthAndOrdersAndIgnoresClientAmountAndRedirect() throws Exception {
        config.setAmountCents(123);
        expectOauth();
        server.expect(requestTo(ORDERS)).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-access-token"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.intent").value("CAPTURE"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.purchase_units[0].amount.value").value("1.23"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.purchase_units[0].amount.currency_code").value("USD"))
                .andExpect(request -> {
                    String id = request.getHeaders().getFirst("PayPal-Request-Id");
                    assertNotNull(id);
                    assertTrue(id.matches("[a-f0-9]{32}"));
                    String resultUrl = "https://app.example.test:8443/payment/result?provider=PAYPAL&orderId=" + id;
                    MockRestRequestMatchers.jsonPath("$.purchase_units[0].reference_id").value(id).match(request);
                    MockRestRequestMatchers.jsonPath("$.payment_source.paypal.experience_context.return_url")
                            .value(resultUrl).match(request);
                    MockRestRequestMatchers.jsonPath("$.payment_source.paypal.experience_context.cancel_url")
                            .value(resultUrl + "&cancelled=1").match(request);
                })
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body(approvalResponse(APPROVAL)));
        var response = mvc.perform(post(URL + "/create").header("X-User-Id", OWNER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"productCode":"BLUE_TICK","amount":1,"returnUrl":"https://evil.example/"}
                                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.provider").value("PAYPAL"))
                .andExpect(jsonPath("$.testMode").value(true)).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.paymentUrl").value(APPROVAL)).andReturn();
        var saved = ArgumentCaptor.forClass(PaymentOrder.class);
        verify(orders).save(saved.capture());
        PaymentOrder order = saved.getValue();
        assertEquals(OWNER, order.getUserId());
        assertEquals(PAYPAL_ID, order.getProviderOrderId());
        assertEquals(123L, order.getAmount());
        assertEquals("USD", order.getCurrency());
        assertEquals(order.getOrderId(), new ObjectMapper().readTree(response.getResponse().getContentAsString())
                .path("orderId").asText());
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://app.example.test", "https://user@app.example.test",
            "https://app.example.test/payment/result", "https://app.example.test?x=1", "//app.example.test",
            "https://app.example.test/#fragment"})
    void unsafeFrontendOriginMakesSandboxUnavailable(String origin) {
        config.setFrontendUrl(origin);
        assertFalse(service.paypalOptions().enabled());
        assertThrows(IllegalStateException.class, () -> service.createPaypal(OWNER, "BLUE_TICK"));
        verifyNoInteractions(orders);
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://www.paypal.com/checkoutnow?token=", "http://www.sandbox.paypal.com/checkoutnow?token=",
            "https://www.sandbox.paypal.com.evil.example/checkoutnow?token=",
            "https://evil@www.sandbox.paypal.com/checkoutnow?token=", "https://www.sandbox.paypal.com:444/checkoutnow?token=",
            "https://www.sandbox.paypal.com/checkoutnow?token=OTHER&token=", "https://www.sandbox.paypal.com/other?token="})
    void unsafeApprovalUrlIsRejectedAndOrderIsNotSaved(String link) {
        expectOauth();
        server.expect(requestTo(ORDERS)).andRespond(withSuccess(approvalResponse(link + PAYPAL_ID), MediaType.APPLICATION_JSON));
        assertThrows(PaypalUpstreamException.class, () -> service.createPaypal(OWNER, "BLUE_TICK"));
        verifyNoInteractions(orders);
    }

    @Test
    void captureRequiresOwnerProviderAndBoundTokenThenSucceedsIdempotently() throws Exception {
        PaymentOrder order = pendingOrder();
        assertThrows(NotFoundException.class, () -> service.capturePaypal(UUID.randomUUID(), LOCAL_ID, PAYPAL_ID));
        order.setProvider("MOMO");
        assertThrows(NotFoundException.class, () -> service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID));
        order.setProvider("PAYPAL");
        assertThrows(IllegalArgumentException.class, () -> service.capturePaypal(OWNER, LOCAL_ID, "WRONGTOKEN"));
        expectOauth();
        expectCapture().andRespond(withSuccess(completed(PAYPAL_ID, LOCAL_ID, "USD", "1.00", "COMPLETED"),
                MediaType.APPLICATION_JSON));
        mvc.perform(post(URL + "/capture").header("X-User-Id", OWNER).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + LOCAL_ID + "\",\"token\":\"" + PAYPAL_ID + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.provider").value("PAYPAL"))
                .andExpect(jsonPath("$.testMode").value(true)).andExpect(jsonPath("$.status").value("SUCCESS"));
        assertEquals("SUCCESS", service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID).status());
        assertEquals(CAPTURE_ID, order.getProviderTransactionNo());
        assertEquals(Instant.parse("2026-01-01T10:11:12Z"), order.getProviderPayDate());
        assertNotNull(order.getCompletedEventId());
        verify(orders).save(order);
        assertLoggedAndEnqueuedOnce();
    }

    @ParameterizedTest
    @CsvSource({"USD,1.01", "EUR,1.00", "USD,1.001"})
    void providerAmountOrCurrencyMismatchCannotComplete(String currency, String amount) {
        PaymentOrder order = pendingOrder();
        expectOauth();
        expectCapture().andRespond(withSuccess(completed(PAYPAL_ID, LOCAL_ID, currency, amount, "COMPLETED"),
                MediaType.APPLICATION_JSON));
        assertThrows(PaypalUpstreamException.class, () -> service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID));
        assertEquals(PaymentStatus.PENDING, order.getStatus());
        verifyNoInteractions(events, outbox);
    }

    @ParameterizedTest
    @CsvSource({"WRONGORDER,0123456789abcdef0123456789abcdef", "8AB12345678901234,WRONGREF"})
    void providerOrderOrLocalReferenceMismatchCannotComplete(String providerId, String reference) {
        PaymentOrder order = pendingOrder();
        expectOauth();
        expectCapture().andRespond(withSuccess(completed(providerId, reference, "USD", "1.00", "COMPLETED"),
                MediaType.APPLICATION_JSON));
        assertThrows(PaypalUpstreamException.class, () -> service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID));
        assertEquals(PaymentStatus.PENDING, order.getStatus());
        verifyNoInteractions(events, outbox);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ALREADY_CAPTURED", "TIMEOUT", "5XX"})
    void ambiguousCaptureUsesOnlyGetToRecoverVerifiedCompletion(String scenario) {
        pendingOrder();
        expectOauth();
        var capture = expectCapture();
        switch (scenario) {
            case "ALREADY_CAPTURED" -> capture.andRespond(withRawStatus(422)
                    .body("{\"details\":[{\"issue\":\"ORDER_ALREADY_CAPTURED\"}]}"));
            case "TIMEOUT" -> capture.andRespond(withException(new SocketTimeoutException("read timed out")));
            case "5XX" -> capture.andRespond(withServerError());
            default -> throw new AssertionError(scenario);
        }
        expectRead(completed(PAYPAL_ID, LOCAL_ID, "USD", "1.00", "COMPLETED"));
        assertEquals("SUCCESS", service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID).status());
        assertLoggedAndEnqueuedOnce();
    }

    @Test
    void pendingRemoteCaptureDoesNotCompleteAndRetryUsesSameIdempotencyKey() {
        pendingOrder();
        expectOauth();
        expectCapture().andRespond(withSuccess(completed(PAYPAL_ID, LOCAL_ID, "USD", "1.00", "PENDING"),
                MediaType.APPLICATION_JSON));
        expectOauth();
        expectCapture().andRespond(withSuccess(completed(PAYPAL_ID, LOCAL_ID, "USD", "1.00", "COMPLETED"),
                MediaType.APPLICATION_JSON));
        assertEquals("PENDING", service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID).status());
        verifyNoInteractions(events, outbox);
        assertEquals("SUCCESS", service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID).status());
        assertLoggedAndEnqueuedOnce();
    }

    @Test
    void adminReconcileOnlyReadsProviderAndRequiresPermission() throws Exception {
        PaymentOrder order = pendingOrder();
        order.setStatus(PaymentStatus.EXPIRED);
        String endpoint = "/api/admin/payments/" + LOCAL_ID + "/reconcile";
        mvc.perform(post(endpoint).header("X-User-Id", OWNER)).andExpect(status().isForbidden());
        expectOauth();
        expectRead("{\"id\":\"" + PAYPAL_ID + "\",\"status\":\"APPROVED\"}");
        expectOauth();
        expectRead(completed(PAYPAL_ID, LOCAL_ID, "USD", "1.00", "COMPLETED"));
        assertThrows(IllegalStateException.class, () -> service.reconcile(LOCAL_ID));
        assertEquals(PaymentStatus.EXPIRED, order.getStatus());
        verifyNoInteractions(events, outbox);
        assertEquals("SUCCESS", service.reconcile(LOCAL_ID).status());
        assertNotNull(order.getCompletedEventId());
        assertLoggedAndEnqueuedOnce();
    }

    @Test
    void captureOnExpiredOrderDoesNotCharge() {
        PaymentOrder order = pendingOrder();
        order.setStatus(PaymentStatus.EXPIRED);
        expectOauth();
        expectRead("{\"id\":\"" + PAYPAL_ID + "\",\"status\":\"APPROVED\"}");
        assertEquals("EXPIRED", service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ID).status());
        verifyNoInteractions(events, outbox);
    }

    private void expectOauth() {
        server.expect(requestTo(API + "/v1/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Basic c2FuZGJveC1jbGllbnQ6c2FuZGJveC1zZWNyZXQ="))
                .andExpect(MockRestRequestMatchers.content()
                        .string("grant_type=client_credentials"))
                .andRespond(withSuccess("{\"access_token\":\"test-access-token\",\"token_type\":\"Bearer\"}",
                        MediaType.APPLICATION_JSON));
    }

    private ResponseActions expectCapture() {
        return server.expect(requestTo(ORDER_URL + "/capture")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-access-token"))
                .andExpect(header("PayPal-Request-Id", "cap-" + LOCAL_ID));
    }

    private void expectRead(String response) {
        server.expect(requestTo(ORDER_URL)).andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer test-access-token"))
                .andRespond(withSuccess(response, MediaType.APPLICATION_JSON));
    }

    private PaymentOrder pendingOrder() {
        var order = new PaymentOrder();
        order.setUserId(OWNER);
        order.setProvider("PAYPAL");
        order.setProviderOrderId(PAYPAL_ID);
        order.setOrderId(LOCAL_ID);
        order.setAmount(100);
        order.setCurrency("USD");
        order.setProductCode("BLUE_TICK");
        order.setExpiredAt(Instant.now().plusSeconds(100));
        when(orders.findByOrderIdForUpdate(LOCAL_ID)).thenReturn(Optional.of(order));
        when(events.insertIfAbsent(any(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        return order;
    }

    private void assertLoggedAndEnqueuedOnce() {
        String eventId = "paypal:" + LOCAL_ID + ":" + CAPTURE_ID;
        verify(events, times(1)).insertIfAbsent(any(), eq(eventId), eq(LOCAL_ID),
                eq("PAYPAL"), eq("00"), eq(CAPTURE_ID), any());
        verify(outbox, times(1)).insertIfAbsent(any(), eq(LOCAL_ID), eq(eventId), any());
    }

    private static String approvalResponse(String link) {
        return "{\"id\":\"" + PAYPAL_ID + "\",\"links\":[{\"rel\":\"payer-action\",\"href\":\"" + link + "\"}]}";
    }

    private static String completed(String id, String reference, String currency, String value, String captureStatus) {
        return """
                {"id":"%s","status":"COMPLETED","purchase_units":[{"reference_id":"%s","payments":{
                  "captures":[{"id":"%s","status":"%s","amount":{"currency_code":"%s","value":"%s"},
                  "create_time":"2026-01-01T10:11:12Z"}]}}]}
                """.formatted(id, reference, CAPTURE_ID, captureStatus, currency, value);
    }
}
