package com.example.payment.service;

import com.example.payment.entity.PaymentOrder;
import com.example.payment.entity.PaymentStatus;
import com.example.payment.exception.NotFoundException;
import com.example.payment.port.PaymentCatalog;
import com.example.payment.port.PaymentGateway;
import com.example.payment.port.PaymentGatewayRegistry;
import com.example.payment.port.ProductPrice;
import com.example.payment.repository.PaymentEventLogRepository;
import com.example.payment.repository.PaymentOrderRepository;
import com.example.payment.repository.PaymentOutboxRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.example.payment.service.PaymentTestData.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceOrderTest {
    @Mock private PaymentOrderRepository orders;
    @Mock private PaymentEventLogRepository events;
    @Mock private PaymentOutboxRepository outbox;
    @Mock private PaymentCatalog catalog;
    @Mock private PaymentGatewayRegistry gateways;
    @Mock private PaymentGateway gateway;
    @Mock private Root<PaymentOrder> root;
    @Mock private CriteriaQuery<?> query;
    @Mock private CriteriaBuilder criteria;
    @Mock private Path<PaymentStatus> statusPath;
    @Mock private Path<UUID> userPath;
    @Mock private Path<String> productPath;
    @Mock private Predicate statusFilter;
    @Mock private Predicate userFilter;
    @Mock private Predicate productFilter;
    @Mock private Predicate allFilters;

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "192.0.2.12"})
    void createSavesPendingOrderBeforePassingCatalogPriceAndExpiryToGateway(String clientIp) {
        var service = service();
        ReflectionTestUtils.setField(service, "pendingTimeoutMinutes", 15L);
        when(gateways.get("VNPAY")).thenReturn(gateway);
        when(gateway.provider()).thenReturn("VNPAY");
        when(catalog.getProduct(PRODUCT)).thenReturn(new ProductPrice(PRODUCT, PRICE, "VND"));
        when(gateway.createPayment(any())).thenReturn("https://checkout.example.test/order");

        var response = service.createPayment(OWNER, PRODUCT, clientIp, "VNPAY");

        var saved = ArgumentCaptor.forClass(PaymentOrder.class);
        var command = ArgumentCaptor.forClass(PaymentGateway.CreatePaymentCommand.class);
        var sequence = inOrder(orders, gateway);
        sequence.verify(orders).save(saved.capture());
        sequence.verify(gateway).createPayment(command.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(OWNER);
        assertThat(saved.getValue().getProvider()).isEqualTo("VNPAY");
        assertThat(saved.getValue().getProductCode()).isEqualTo(PRODUCT);
        assertThat(saved.getValue().getAmount()).isEqualTo(PRICE);
        assertThat(saved.getValue().getCurrency()).isEqualTo("VND");
        assertThat(saved.getValue().getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(command.getValue().orderId()).matches("[0-9a-f]{32}").isEqualTo(response.orderId());
        assertThat(command.getValue().orderId()).isEqualTo(saved.getValue().getOrderId());
        assertThat(command.getValue().orderInfo()).isEqualTo(saved.getValue().getOrderInfo());
        assertThat(command.getValue().amount()).isEqualTo(PRICE);
        assertThat(command.getValue().clientIp()).isEqualTo("192.0.2.12".equals(clientIp) ? clientIp : "127.0.0.1");
        assertThat(Duration.between(command.getValue().createDate(), command.getValue().expireDate()))
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(response.expiresAt()).isEqualTo(saved.getValue().getExpiredAt())
                .isEqualTo(command.getValue().expireDate());
        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.paymentUrl()).isEqualTo("https://checkout.example.test/order");
        verifyNoInteractions(events, outbox);
    }

    @Test
    void unknownProductStopsBeforeCreatingAnOrderOrCallingGateway() {
        when(gateways.get("VNPAY")).thenReturn(gateway);
        when(catalog.getProduct("UNKNOWN")).thenThrow(new IllegalArgumentException("Unknown product: UNKNOWN"));

        assertThatThrownBy(() -> service().createPayment(OWNER, "UNKNOWN", null, "VNPAY"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Unknown product: UNKNOWN");

        verifyNoInteractions(orders, gateway, events, outbox);
    }

    @Test
    void persistenceFailureStopsBeforeGatewayCheckout() {
        var failure = new IllegalStateException("database not writable");
        when(gateways.get("VNPAY")).thenReturn(gateway);
        when(gateway.provider()).thenReturn("VNPAY");
        when(catalog.getProduct(PRODUCT)).thenReturn(new ProductPrice(PRODUCT, PRICE, "VND"));
        when(orders.save(any())).thenThrow(failure);

        assertThatThrownBy(() -> service().createPayment(OWNER, PRODUCT, null, "VNPAY")).isSameAs(failure);

        verify(gateway, never()).createPayment(any());
        verifyNoInteractions(events, outbox);
    }

    @Test
    void gatewayTimeoutPropagatesWithoutEnqueueingCompletion() {
        var timeout = new IllegalStateException("provider unavailable", new SocketTimeoutException("fixture timeout"));
        when(gateways.get("VNPAY")).thenReturn(gateway);
        when(gateway.provider()).thenReturn("VNPAY");
        when(catalog.getProduct(PRODUCT)).thenReturn(new ProductPrice(PRODUCT, PRICE, "VND"));
        when(gateway.createPayment(any())).thenThrow(timeout);

        assertThatThrownBy(() -> service().createPayment(OWNER, PRODUCT, null, "VNPAY")).isSameAs(timeout);

        verify(orders).save(argThat(order -> order.getStatus() == PaymentStatus.PENDING));
        verifyNoInteractions(events, outbox);
    }

    @Test
    void getOrderShowsOwnerAndAdminTheSameDtoAndHidesItFromOtherUsers() {
        var order = order(PaymentStatus.SUCCESS);
        when(orders.findByOrderId(ORDER_ID)).thenReturn(Optional.of(order));
        var service = service();

        var response = service.getOrder(OWNER, false, ORDER_ID);

        assertThat(response.orderId()).isEqualTo(ORDER_ID);
        assertThat(response.productCode()).isEqualTo(PRODUCT);
        assertThat(response.amount()).isEqualTo(PRICE);
        assertThat(response.currency()).isEqualTo("VND");
        assertThat(response.status()).isEqualTo("SUCCESS");
        assertThat(response.createdAt()).isEqualTo(CREATED);
        assertThat(service.getOrder(VISITOR, true, ORDER_ID)).isEqualTo(response);
        assertThatThrownBy(() -> service.getOrder(VISITOR, false, ORDER_ID))
                .isInstanceOf(NotFoundException.class).hasMessage("Order not found");
        assertThatThrownBy(() -> service.getOrder(OWNER, false, "missing"))
                .isInstanceOf(NotFoundException.class).hasMessage("Order not found");
        verify(orders, never()).save(any());
    }

    @Test
    void listMinePreservesPageMetadataAndScopesQueryToCaller() {
        var pageable = PageRequest.of(1, 2);
        when(orders.findByUserIdOrderByCreatedAtDesc(OWNER, pageable))
                .thenReturn(new PageImpl<>(List.of(order(PaymentStatus.PENDING)), pageable, 3));

        var page = service().listMine(OWNER, pageable);

        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getPageable()).isEqualTo(pageable);
        assertThat(page.getContent()).singleElement().satisfies(row -> {
            assertThat(row.orderId()).isEqualTo(ORDER_ID);
            assertThat(row.status()).isEqualTo("PENDING");
        });
    }

    @Test
    void listAllTrimsAndNormalizesActiveFiltersBeforeConjoiningPredicates() {
        var pageable = PageRequest.of(0, 6);
        when(root.<PaymentStatus>get("status")).thenReturn(statusPath);
        when(root.<UUID>get("userId")).thenReturn(userPath);
        when(root.<String>get("productCode")).thenReturn(productPath);
        when(criteria.equal(statusPath, PaymentStatus.SUCCESS)).thenReturn(statusFilter);
        when(criteria.equal(userPath, OWNER)).thenReturn(userFilter);
        when(criteria.equal(productPath, PRODUCT)).thenReturn(productFilter);
        when(criteria.and(statusFilter, userFilter, productFilter)).thenReturn(allFilters);
        when(orders.findAll(anyOrderSpecification(), eq(pageable))).thenAnswer(call -> {
            Specification<PaymentOrder> specification = call.getArgument(0);
            assertThat(specification.toPredicate(root, query, criteria)).isSameAs(allFilters);
            return new PageImpl<>(List.of(order(PaymentStatus.SUCCESS)), pageable, 1);
        });

        var page = service().listAll(" success ", OWNER, " " + PRODUCT + " ", pageable);

        assertThat(page.getContent()).singleElement().satisfies(row -> assertThat(row.status()).isEqualTo("SUCCESS"));
        verify(criteria).and(statusFilter, userFilter, productFilter);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" "})
    void listAllTreatsNullAndBlankFiltersAsUnrestricted(String absentFilter) {
        var pageable = PageRequest.of(0, 4);
        when(criteria.and(new Predicate[0])).thenReturn(allFilters);
        when(orders.findAll(anyOrderSpecification(), eq(pageable))).thenAnswer(call -> {
            Specification<PaymentOrder> specification = call.getArgument(0);
            assertThat(specification.toPredicate(root, query, criteria)).isSameAs(allFilters);
            return Page.empty(pageable);
        });

        var page = service().listAll(absentFilter, null, absentFilter, pageable);

        assertThat(page).isEmpty();
        assertThat(page.getPageable()).isEqualTo(pageable);
        verifyNoInteractions(root);
        verify(criteria).and(new Predicate[0]);
    }

    private static Specification<PaymentOrder> anyOrderSpecification() {
        return org.mockito.ArgumentMatchers.<Specification<PaymentOrder>>any();
    }

    private PaymentService service() {
        return new PaymentService(orders, events, outbox, catalog, gateways, new PaymentStateMachine());
    }
}
