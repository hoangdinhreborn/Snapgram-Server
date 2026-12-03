package com.example.payment.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfigPaymentCatalogTest {
    private final ConfigPaymentCatalog catalog = new ConfigPaymentCatalog();

    @ParameterizedTest
    @ValueSource(strings = {"UNKNOWN", "", "blue_tick"})
    void rejectsProductCodesThatAreNotConfigured(String code) {
        assertThatThrownBy(() -> catalog.getProduct(code))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unknown product: " + code);
    }
}
