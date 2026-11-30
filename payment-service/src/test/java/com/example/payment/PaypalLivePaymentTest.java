package com.example.payment;

import com.example.payment.adapter.paypal.PaypalGateway;
import com.example.payment.adapter.paypal.PaypalLiveProperties;
import com.example.payment.adapter.paypal.PaypalSandboxProperties;
import com.example.payment.controller.AdminPaymentController;
import com.example.payment.controller.PaypalPaymentController;
import com.example.payment.controller.PaypalWebhookController;
import com.example.payment.entity.PaymentOrder;
import com.example.payment.entity.PaymentStatus;
import com.example.payment.exception.GlobalExceptionHandler;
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

class PaypalLivePaymentTest {
    private static final String LIVE_API = "https://api-m.paypal.com";
    private static final String LIVE_ORDERS = LIVE_API + "/v2/checkout/orders";
    private static final String SANDBOX_API = "https://api-m.sandbox.paypal.com";
    private static final String LOCAL_ID = "0123456789abcdef0123456789abcdef";
    private static final String PAYPAL_ORDER_ID = "5LV12345678901234";
    private static final String CAPTURE_ID = "9CP12345678901234";
    private static final String REFUND_ID = "7RF12345678901234";
    private static final String WEBHOOK_ID = "55R47350WW3567637";
    private static final String MERCHANT_ID = "MERCHANTLIVE123";
    private static final String APPROVAL = "https://www.paypal.com/checkoutnow?token=" + PAYPAL_ORDER_ID;
    private static final UUID OWNER = UUID.randomUUID();

    private final PaypalLiveProperties liveConfig = new PaypalLiveProperties();
    private final PaypalSandboxProperties sandboxConfig = new PaypalSandboxProperties();
    private final PaymentOrderRepository orders = mock(PaymentOrderRepository.class);
    private final PaymentEventLogRepository events = mock(PaymentEventLogRepository.class);
    private final PaymentOutboxRepository outbox = mock(PaymentOutboxRepository.class);
    private MockRestServiceServer server;
    private PaymentService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var client = RestClient.builder();
        server = MockRestServiceServer.bindTo(client).build();

        liveConfig.setEnabled(true);
        liveConfig.setClientId("live-client");
        liveConfig.setClientSecret("live-secret");
        liveConfig.setWebhookId(WEBHOOK_ID);
        liveConfig.setMerchantId(MERCHANT_ID);
        liveConfig.setAmountCents(799);
        liveConfig.setFrontendUrl("https://app.maintaindev.id.vn");

        sandboxConfig.setEnabled(true);
        sandboxConfig.setClientId("sandbox-client");
        sandboxConfig.setClientSecret("sandbox-secret");
        sandboxConfig.setAmountCents(100);
        sandboxConfig.setFrontendUrl("https://app.maintaindev.id.vn");

        var gateway = new PaypalGateway(liveConfig, sandboxConfig, new ObjectMapper(), client.build());
        service = new PaymentService(orders, events, outbox, new ConfigPaymentCatalog(), null,
                new PaymentStateMachine(), gateway);
        ReflectionTestUtils.setField(service, "pendingTimeoutMinutes", 15L);
        mvc = MockMvcBuilders.standaloneSetup(
                        new PaypalPaymentController(service),
                        new PaypalWebhookController(service),
                        new AdminPaymentController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void verifyServer() {
        server.verify();
    }

    @Test
    void liveRequiresExplicitPriceWebhookIdAndHttpsAndTakesPriorityOverSandbox() throws Exception {
        mvc.perform(get("/api/payments/paypal/options").header("X-User-Id", OWNER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.amount").value(799))
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.testMode").value(false));

        // Without explicit Live price (> 0), Live must NOT activate (falls back to Sandbox if enabled)
        liveConfig.setAmountCents(0);
        assertFalse(liveConfig.isAvailable());
        assertTrue(service.paypalOptions().testMode());

        // Without Webhook ID, Live must NOT activate
        liveConfig.setAmountCents(799);
        liveConfig.setWebhookId("");
        assertFalse(liveConfig.isAvailable());

        // HTTP localhost is rejected for Live
        liveConfig.setWebhookId(WEBHOOK_ID);
        liveConfig.setFrontendUrl("http://localhost:3000");
        assertFalse(liveConfig.isAvailable());

        verifyNoInteractions(outbox);
    }

    @Test
    void liveCreatePersistsLiveModeAndRejectsSandboxApprovalUrl() throws Exception {
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS)).andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.purchase_units[0].amount.value").value("7.99"))
                .andExpect(MockRestRequestMatchers.jsonPath("$.purchase_units[0].amount.currency_code").value("USD"))
                .andExpect(request -> {
                    String id = request.getHeaders().getFirst("PayPal-Request-Id");
                    assertNotNull(id);
                    MockRestRequestMatchers.jsonPath("$.purchase_units[0].reference_id").value(id).match(request);
                    MockRestRequestMatchers.jsonPath("$.purchase_units[0].custom_id").value(id).match(request);
                })
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"id\":\"" + PAYPAL_ORDER_ID + "\",\"links\":[{\"rel\":\"payer-action\",\"href\":\"" + APPROVAL + "\"}]}"));

        mvc.perform(post("/api/payments/paypal/create").header("X-User-Id", OWNER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productCode\":\"BLUE_TICK\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.provider").value("PAYPAL"))
                .andExpect(jsonPath("$.testMode").value(false))
                .andExpect(jsonPath("$.paymentUrl").value(APPROVAL));

        var saved = ArgumentCaptor.forClass(PaymentOrder.class);
        verify(orders).save(saved.capture());
        assertEquals("LIVE", saved.getValue().getProviderMode());
        assertEquals(799L, saved.getValue().getAmount());
        assertEquals("USD", saved.getValue().getCurrency());

        // Sandbox approval link returned for a Live order must be rejected
        server.verify();
        server.reset();
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS)).andRespond(withSuccess(
                "{\"id\":\"" + PAYPAL_ORDER_ID + "\",\"links\":[{\"rel\":\"payer-action\",\"href\":\"https://www.sandbox.paypal.com/checkoutnow?token=" + PAYPAL_ORDER_ID + "\"}]}",
                MediaType.APPLICATION_JSON));
        assertThrows(PaypalUpstreamException.class, () -> service.createPaypal(OWNER, "BLUE_TICK"));
        verifyNoInteractions(outbox);
    }

    @Test
    void liveCaptureGrantsBlueTickOnceViaOutboxEvenWithRetryAndWebhook() throws Exception {
        PaymentOrder order = liveOrder(PaymentStatus.PENDING);
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID + "/capture"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("PayPal-Request-Id", "cap-" + LOCAL_ID))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "COMPLETED", "7.99", "USD", MERCHANT_ID),
                        MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/payments/paypal/capture").header("X-User-Id", OWNER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + LOCAL_ID + "\",\"token\":\"" + PAYPAL_ORDER_ID + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.testMode").value(false));

        assertNotNull(order.getCompletedEventId());
        assertEquals("PAYPAL_LIVE", order.getProviderChannel());
        verify(events, times(1)).insertIfAbsent(any(), eq("paypal:" + LOCAL_ID + ":" + CAPTURE_ID),
                eq(LOCAL_ID), eq("PAYPAL"), eq("00"), eq(CAPTURE_ID), any());
        verify(outbox, times(1)).insertIfAbsent(any(), eq(LOCAL_ID), eq("paypal:" + LOCAL_ID + ":" + CAPTURE_ID), any());

        // Second capture call is idempotent and does not call PayPal or enqueue outbox again
        assertEquals("SUCCESS", service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ORDER_ID).status());

        // Duplicate PAYMENT.CAPTURE.COMPLETED webhook is also a no-op
        server.verify();
        server.reset();
        expectWebhookVerifySuccess();
        postWebhook(completedWebhookJson()).andExpect(status().isOk());
        verify(outbox, times(1)).insertIfAbsent(any(), anyString(), anyString(), any());
    }

    @Test
    void liveWebhookCompletesOrderWhenBrowserClosedBeforeCaptureReturn() throws Exception {
        PaymentOrder order = liveOrder(PaymentStatus.PENDING);
        when(orders.findByProviderAndProviderOrderIdForUpdate("PAYPAL", PAYPAL_ORDER_ID))
                .thenReturn(Optional.of(order));
        expectWebhookVerifySuccess();
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "COMPLETED", "7.99", "USD", MERCHANT_ID),
                        MediaType.APPLICATION_JSON));

        postWebhook(completedWebhookJson()).andExpect(status().isOk());

        assertEquals(PaymentStatus.SUCCESS, order.getStatus());
        assertNotNull(order.getCompletedEventId());
        verify(outbox, times(1)).insertIfAbsent(any(), eq(LOCAL_ID), eq("paypal:" + LOCAL_ID + ":" + CAPTURE_ID), any());
    }

    @Test
    void liveCaptureTimeoutRecoversFromLiveGetAndEnqueuesOnce() {
        PaymentOrder order = liveOrder(PaymentStatus.PENDING);
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID + "/capture"))
                .andRespond(withException(new SocketTimeoutException("read timed out")));
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "COMPLETED", "7.99", "USD", MERCHANT_ID),
                        MediaType.APPLICATION_JSON));

        var result = service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ORDER_ID);
        assertEquals("SUCCESS", result.status());
        verify(outbox, times(1)).insertIfAbsent(any(), eq(LOCAL_ID), eq("paypal:" + LOCAL_ID + ":" + CAPTURE_ID), any());
    }

    @Test
    void webhookRejectsMissingHeadersInvalidCertUrlAndFailedVerification() throws Exception {
        // Missing headers -> 400
        mvc.perform(post("/api/payments/paypal/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completedWebhookJson()))
                .andExpect(status().isBadRequest());

        // Non-PayPal cert URL -> 400 without calling PayPal
        mvc.perform(post("/api/payments/paypal/webhook")
                        .header("PAYPAL-TRANSMISSION-ID", "tx-1")
                        .header("PAYPAL-TRANSMISSION-TIME", "2026-11-30T06:00:00Z")
                        .header("PAYPAL-CERT-URL", "https://evil.example/cert.pem")
                        .header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                        .header("PAYPAL-TRANSMISSION-SIG", "sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(completedWebhookJson()))
                .andExpect(status().isBadRequest());

        // PayPal returns verification_status=FAILURE -> 400
        expectLiveOauth();
        server.expect(requestTo(LIVE_API + "/v1/notifications/verify-webhook-signature"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.webhook_id").value(WEBHOOK_ID))
                .andRespond(withSuccess("{\"verification_status\":\"FAILURE\"}", MediaType.APPLICATION_JSON));
        postWebhook(completedWebhookJson()).andExpect(status().isBadRequest());
        verifyNoInteractions(orders, events, outbox);
    }

    @ParameterizedTest
    @CsvSource({
            "7.98, USD, MERCHANTLIVE123",
            "7.99, EUR, MERCHANTLIVE123",
            "7.99, USD, WRONGMERCHANT"
    })
    void webhookRejectsMismatchedAmountCurrencyOrMerchantOnPayPalVerify(
            String amount, String currency, String merchantId) throws Exception {
        PaymentOrder order = liveOrder(PaymentStatus.PENDING);
        when(orders.findByProviderAndProviderOrderIdForUpdate("PAYPAL", PAYPAL_ORDER_ID))
                .thenReturn(Optional.of(order));
        expectWebhookVerifySuccess();
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "COMPLETED", amount, currency, merchantId),
                        MediaType.APPLICATION_JSON));

        postWebhook(completedWebhookJson()).andExpect(status().isBadGateway());
        assertEquals(PaymentStatus.PENDING, order.getStatus());
        verifyNoInteractions(events, outbox);
    }

    @Test
    void fullRefundAndOutOfOrderCompletedWebhookNeverRegrantBlueTick() throws Exception {
        PaymentOrder order = liveOrder(PaymentStatus.SUCCESS);
        order.setProviderTransactionNo(CAPTURE_ID);
        when(orders.findByProviderAndProviderTransactionNoForUpdate("PAYPAL", CAPTURE_ID))
                .thenReturn(Optional.of(order));
        when(orders.findByProviderAndProviderOrderIdForUpdate("PAYPAL", PAYPAL_ORDER_ID))
                .thenReturn(Optional.of(order));

        expectWebhookVerifySuccess();
        expectLiveOauth();
        server.expect(requestTo(LIVE_API + "/v2/payments/refunds/" + REFUND_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(refundJson("7.99"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "REFUNDED", "7.99", "USD", MERCHANT_ID),
                        MediaType.APPLICATION_JSON));

        postWebhook(refundedWebhookJson("7.99")).andExpect(status().isOk());

        assertEquals(PaymentStatus.REFUNDED, order.getStatus());
        assertTrue(order.isNeedsManualReview());
        assertNotNull(order.getReviewNote());
        assertTrue(order.getReviewNote().contains(REFUND_ID));
        verify(events).insertIfAbsent(any(), eq("paypal:refund:" + LOCAL_ID + ":" + REFUND_ID),
                eq(LOCAL_ID), eq("PAYPAL"), eq("REFUND"), eq(REFUND_ID), any());
        verifyNoInteractions(outbox);

        // Delayed PAYMENT.CAPTURE.COMPLETED arriving after refund must NOT flip back to SUCCESS or enqueue outbox
        server.verify();
        server.reset();
        expectWebhookVerifySuccess();
        postWebhook(completedWebhookJson()).andExpect(status().isOk());
        assertEquals(PaymentStatus.REFUNDED, order.getStatus());
        verifyNoInteractions(outbox);

        // Capture return on REFUNDED order must also never re-grant
        assertEquals("REFUNDED", service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ORDER_ID).status());
        verifyNoInteractions(outbox);
    }

    @Test
    void partialRefundFlagsManualReviewWithoutMarkingOrderRefunded() throws Exception {
        PaymentOrder order = liveOrder(PaymentStatus.SUCCESS);
        order.setProviderTransactionNo(CAPTURE_ID);
        when(orders.findByProviderAndProviderTransactionNoForUpdate("PAYPAL", CAPTURE_ID))
                .thenReturn(Optional.of(order));

        expectWebhookVerifySuccess();
        expectLiveOauth();
        server.expect(requestTo(LIVE_API + "/v2/payments/refunds/" + REFUND_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(refundJson("2.00"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "PARTIALLY_REFUNDED", "7.99", "USD", MERCHANT_ID),
                        MediaType.APPLICATION_JSON));

        postWebhook(refundedWebhookJson("2.00")).andExpect(status().isOk());

        assertEquals(PaymentStatus.SUCCESS, order.getStatus());
        assertTrue(order.isNeedsManualReview());
        assertTrue(order.getReviewNote().contains("Partial refund 2.00 USD"));
        verify(events).insertIfAbsent(any(), eq("paypal:partial_refund:" + LOCAL_ID + ":" + REFUND_ID),
                eq(LOCAL_ID), eq("PAYPAL"), eq("PREFUND"), eq(REFUND_ID), any());
        verifyNoInteractions(outbox);
    }

    @Test
    void captureReversedMarksRefundedAndFlagsManualReview() throws Exception {
        PaymentOrder order = liveOrder(PaymentStatus.SUCCESS);
        order.setProviderTransactionNo(CAPTURE_ID);
        when(orders.findByProviderAndProviderOrderIdForUpdate("PAYPAL", PAYPAL_ORDER_ID))
                .thenReturn(Optional.of(order));

        expectWebhookVerifySuccess();
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "REVERSED", "7.99", "USD", MERCHANT_ID),
                        MediaType.APPLICATION_JSON));

        String reversedWebhook = """
                {"id":"WH-REV-1","event_type":"PAYMENT.CAPTURE.REVERSED",
                 "resource":{"id":"%s","custom_id":"%s",
                   "supplementary_data":{"related_ids":{"order_id":"%s"}}}}
                """.formatted(CAPTURE_ID, LOCAL_ID, PAYPAL_ORDER_ID);
        postWebhook(reversedWebhook).andExpect(status().isOk());

        assertEquals(PaymentStatus.REFUNDED, order.getStatus());
        assertTrue(order.isNeedsManualReview());
        verify(events).insertIfAbsent(any(), eq("paypal:reversed:" + LOCAL_ID + ":" + CAPTURE_ID),
                eq(LOCAL_ID), eq("PAYPAL"), eq("REVERSED"), eq(CAPTURE_ID), any());
        verifyNoInteractions(outbox);
    }

    @Test
    void legacyNullOrSandboxOrderUsesSandboxApiAndGrantsBlueTickOnCompletion() throws Exception {
        // Legacy order (providerMode=null) treated as SANDBOX even when Live is enabled
        PaymentOrder legacy = liveOrder(PaymentStatus.PENDING);
        legacy.setProviderMode(null);
        legacy.setAmount(100);

        // Live webhook ignores Sandbox/legacy orders completely
        when(orders.findByProviderAndProviderOrderIdForUpdate("PAYPAL", PAYPAL_ORDER_ID))
                .thenReturn(Optional.of(legacy));
        expectWebhookVerifySuccess();
        postWebhook(completedWebhookJson()).andExpect(status().isOk());
        assertEquals(PaymentStatus.PENDING, legacy.getStatus());
        verifyNoInteractions(outbox);

        // Capturing legacy/Sandbox order calls SANDBOX API (NOT Live API) and enqueues Blue Tick outbox once
        server.verify();
        server.reset();
        server.expect(requestTo(SANDBOX_API + "/v1/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"sandbox-token\",\"token_type\":\"Bearer\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(SANDBOX_API + "/v2/checkout/orders/" + PAYPAL_ORDER_ID + "/capture"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "COMPLETED", "1.00", "USD", "SBXMERCH"),
                        MediaType.APPLICATION_JSON));

        var res = service.capturePaypal(OWNER, LOCAL_ID, PAYPAL_ORDER_ID);
        assertEquals("SUCCESS", res.status());
        assertTrue(res.testMode());
        assertNotNull(legacy.getCompletedEventId());
        verify(outbox, times(1)).insertIfAbsent(any(), eq(LOCAL_ID), eq("paypal:" + LOCAL_ID + ":" + CAPTURE_ID), any());
    }

    @Test
    void sandboxWebhookVerifiesAgainstSandboxApiAndGrantsBlueTickOnce() throws Exception {
        liveConfig.setEnabled(false);
        liveConfig.setWebhookId("");
        sandboxConfig.setWebhookId("SBXWEBHOOK123");

        PaymentOrder sbx = liveOrder(PaymentStatus.PENDING);
        sbx.setProviderMode("SANDBOX");
        sbx.setAmount(100);
        when(orders.findByProviderAndProviderOrderIdForUpdate("PAYPAL", PAYPAL_ORDER_ID))
                .thenReturn(Optional.of(sbx));

        server.expect(requestTo(SANDBOX_API + "/v1/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"sbx-token\",\"token_type\":\"Bearer\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(SANDBOX_API + "/v1/notifications/verify-webhook-signature"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.webhook_id").value("SBXWEBHOOK123"))
                .andRespond(withSuccess("{\"verification_status\":\"SUCCESS\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(SANDBOX_API + "/v1/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"sbx-token\",\"token_type\":\"Bearer\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(SANDBOX_API + "/v2/checkout/orders/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "COMPLETED", "1.00", "USD", "SBXMERCH"),
                        MediaType.APPLICATION_JSON));

        postWebhook(completedWebhookJson()).andExpect(status().isOk());

        assertEquals(PaymentStatus.SUCCESS, sbx.getStatus());
        assertNotNull(sbx.getCompletedEventId());
        verify(outbox, times(1)).insertIfAbsent(any(), eq(LOCAL_ID), eq("paypal:" + LOCAL_ID + ":" + CAPTURE_ID), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "EXPIRED"})
    void adminReconcileLiveOrderQueriesOnlyAndGrantsBlueTickOnce(String initialStatus) {
        PaymentOrder order = liveOrder(PaymentStatus.valueOf(initialStatus));
        expectLiveOauth();
        server.expect(requestTo(LIVE_ORDERS + "/" + PAYPAL_ORDER_ID)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(liveOrderJson("COMPLETED", "COMPLETED", "7.99", "USD", MERCHANT_ID),
                        MediaType.APPLICATION_JSON));

        var res = service.reconcile(LOCAL_ID);
        assertEquals("SUCCESS", res.status());
        assertFalse(res.testMode());
        assertNotNull(order.getCompletedEventId());
        verify(outbox, times(1)).insertIfAbsent(any(), eq(LOCAL_ID), eq("paypal:" + LOCAL_ID + ":" + CAPTURE_ID), any());
    }

    private void expectLiveOauth() {
        server.expect(requestTo(LIVE_API + "/v1/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Basic bGl2ZS1jbGllbnQ6bGl2ZS1zZWNyZXQ="))
                .andRespond(withSuccess("{\"access_token\":\"live-access-token\",\"token_type\":\"Bearer\"}",
                        MediaType.APPLICATION_JSON));
    }

    private void expectWebhookVerifySuccess() {
        expectLiveOauth();
        server.expect(requestTo(LIVE_API + "/v1/notifications/verify-webhook-signature"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(MockRestRequestMatchers.jsonPath("$.webhook_id").value(WEBHOOK_ID))
                .andRespond(withSuccess("{\"verification_status\":\"SUCCESS\"}", MediaType.APPLICATION_JSON));
    }

    private org.springframework.test.web.servlet.ResultActions postWebhook(String body) throws Exception {
        return mvc.perform(post("/api/payments/paypal/webhook")
                .header("PAYPAL-TRANSMISSION-ID", "tx-123")
                .header("PAYPAL-TRANSMISSION-TIME", "2026-11-30T06:00:00Z")
                .header("PAYPAL-CERT-URL", "https://api.paypal.com/v1/notifications/certs/CERT-360caa42")
                .header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .header("PAYPAL-TRANSMISSION-SIG", "valid-sig")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private PaymentOrder liveOrder(PaymentStatus status) {
        var order = new PaymentOrder();
        order.setUserId(OWNER);
        order.setProvider("PAYPAL");
        order.setProviderMode("LIVE");
        order.setProviderOrderId(PAYPAL_ORDER_ID);
        order.setOrderId(LOCAL_ID);
        order.setAmount(799L);
        order.setCurrency("USD");
        order.setProductCode("BLUE_TICK");
        order.setStatus(status);
        order.setExpiredAt(Instant.now().plusSeconds(300));
        when(orders.findByOrderIdForUpdate(LOCAL_ID)).thenReturn(Optional.of(order));
        when(events.insertIfAbsent(any(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        return order;
    }

    private static String completedWebhookJson() {
        return """
                {"id":"WH-COMP-1","event_type":"PAYMENT.CAPTURE.COMPLETED",
                 "resource":{"id":"%s","custom_id":"%s",
                   "amount":{"currency_code":"USD","value":"7.99"},
                   "supplementary_data":{"related_ids":{"order_id":"%s"}}}}
                """.formatted(CAPTURE_ID, LOCAL_ID, PAYPAL_ORDER_ID);
    }

    private static String refundedWebhookJson(String value) {
        return """
                {"id":"WH-REF-1","event_type":"PAYMENT.CAPTURE.REFUNDED",
                 "resource":{"id":"%s","custom_id":"%s",
                   "amount":{"currency_code":"USD","value":"%s"},
                   "links":[{"rel":"up","href":"https://api.paypal.com/v2/payments/captures/%s"}]}}
                """.formatted(REFUND_ID, LOCAL_ID, value, CAPTURE_ID);
    }

    private static String refundJson(String value) {
        return """
                {"id":"%s","status":"COMPLETED",
                 "amount":{"currency_code":"USD","value":"%s"},
                 "links":[{"rel":"up","href":"https://api.paypal.com/v2/payments/captures/%s"}]}
                """.formatted(REFUND_ID, value, CAPTURE_ID);
    }

    private static String liveOrderJson(String orderStatus, String captureStatus,
                                        String amount, String currency, String merchantId) {
        return """
                {"id":"%s","status":"%s","purchase_units":[{
                  "reference_id":"%s",
                  "payee":{"merchant_id":"%s"},
                  "payments":{"captures":[{
                    "id":"%s","status":"%s",
                    "amount":{"currency_code":"%s","value":"%s"},
                    "create_time":"2026-11-30T06:05:00Z"
                  }]}
                }]}
                """.formatted(PAYPAL_ORDER_ID, orderStatus, LOCAL_ID, merchantId,
                CAPTURE_ID, captureStatus, currency, amount);
    }
}
