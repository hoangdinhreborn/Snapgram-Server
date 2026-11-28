package com.example.auth.dto.validation;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.params.provider.Arguments;

import java.util.Arrays;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

final class DtoValidation implements AutoCloseable {
    private final ValidatorFactory factory = Validation.buildDefaultValidatorFactory();
    private final ObjectMapper mapper = new ObjectMapper();

    void assertValidRequest(Class<?> type, String json) throws Exception {
        assertThat(factory.getValidator().validate(mapper.readValue(json, type))).isEmpty();
    }

    void assertConstraints(Class<?> type, String property, Object value, Class<?>[] expected) {
        var violations = factory.getValidator().validateValue(type, property, value);
        assertThat(violations).allSatisfy(violation ->
                assertThat(violation.getPropertyPath().toString()).isEqualTo(property));
        assertThat(violations.stream().map(v -> v.getConstraintDescriptor().getAnnotation().annotationType().getName()))
                .containsExactlyInAnyOrder(Arrays.stream(expected).map(Class::getName).toArray(String[]::new));
    }

    static Stream<Arguments> required(Class<?> type, String property, Class<?>... additionalBlankConstraints) {
        Class<?>[] blankConstraints = Arrays.copyOf(additionalBlankConstraints, additionalBlankConstraints.length + 1);
        blankConstraints[additionalBlankConstraints.length] = NotBlank.class;
        return Stream.of(test(type, property, null, NotBlank.class),
                test(type, property, "", blankConstraints), test(type, property, " ", blankConstraints));
    }

    static Stream<Arguments> lengths(Class<?> type, String property, int min, int max) {
        return Stream.of(test(type, property, "a".repeat(min - 1), Size.class),
                test(type, property, "a".repeat(min)), test(type, property, "a".repeat(max)),
                test(type, property, "a".repeat(max + 1), Size.class));
    }

    static Stream<Arguments> requiredEmail(Class<?> type, String property) {
        return Stream.of(test(type, property, null, NotBlank.class),
                test(type, property, "", NotBlank.class),
                test(type, property, " ", NotBlank.class, Email.class));
    }

    static Stream<Arguments> maxLength(Class<?> type, String property, int max) {
        return Stream.of(test(type, property, "a".repeat(max)),
                test(type, property, "a".repeat(max + 1), Size.class));
    }

    static Arguments test(Class<?> type, String property, Object value, Class<?>... expected) {
        return Arguments.of(type, property, value, expected);
    }

    static String emailOfLength(int length) {
        return "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "."
                + "d".repeat(length - 196) + ".io";
    }

    @Override
    public void close() {
        factory.close();
    }
}
