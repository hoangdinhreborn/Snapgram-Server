package com.example.auth.dto.validation;

import com.example.auth.dto.admin.AssignRoleRequest;
import com.example.auth.dto.admin.BanUserRequest;
import com.example.auth.dto.admin.BootstrapAdminRequest;
import com.example.auth.dto.admin.CreateAdminUserRequest;
import com.example.auth.dto.admin.UpdateAdminUserRequest;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static com.example.auth.dto.validation.DtoValidation.*;

class AdminRequestValidationTest {
    @AutoClose
    private static final DtoValidation VALIDATION = new DtoValidation();

    @ParameterizedTest(name = "{0}")
    @MethodSource("validRequests")
    void acceptsMinimalValidRequest(Class<?> type, String json) throws Exception {
        VALIDATION.assertValidRequest(type, json);
    }

    @ParameterizedTest(name = "{index} {0}.{1}")
    @MethodSource("propertyCases")
    void validatesPropertyBoundariesAndFormats(Class<?> type, String property, Object value, Class<?>[] expected) {
        VALIDATION.assertConstraints(type, property, value, expected);
    }

    private static Stream<Arguments> validRequests() {
        return Stream.of(
                Arguments.of(CreateAdminUserRequest.class, "{\"username\":\"a.b\",\"email\":\"maya@example.test\",\"password\":\"pass1234\"}"),
                Arguments.of(UpdateAdminUserRequest.class, "{}"),
                Arguments.of(AssignRoleRequest.class, "{\"role\":\"SUPPORT\"}"),
                Arguments.of(BootstrapAdminRequest.class, "{\"usernameOrEmail\":\"maya\",\"secretKey\":\"fixture\"}"),
                Arguments.of(BanUserRequest.class, "{\"reason\":\"Policy violation\"}")
        );
    }

    private static Stream<Arguments> propertyCases() {
        return Stream.of(
                required(CreateAdminUserRequest.class, "username", Size.class, Pattern.class),
                lengths(CreateAdminUserRequest.class, "username", 3, 50),
                Stream.of(test(CreateAdminUserRequest.class, "username", "bad name", Pattern.class)),
                requiredEmail(CreateAdminUserRequest.class, "email"),
                Stream.of(test(CreateAdminUserRequest.class, "email", "invalid-address", Email.class)),
                Stream.of(test(CreateAdminUserRequest.class, "email", emailOfLength(255))),
                Stream.of(test(CreateAdminUserRequest.class, "email", emailOfLength(256), Size.class)),
                required(CreateAdminUserRequest.class, "password", Size.class),
                lengths(CreateAdminUserRequest.class, "password", 8, 128),
                maxLength(CreateAdminUserRequest.class, "displayName", 100),
                Stream.of(test(UpdateAdminUserRequest.class, "email", "invalid-address", Email.class)),
                Stream.of(test(UpdateAdminUserRequest.class, "email", emailOfLength(255))),
                Stream.of(test(UpdateAdminUserRequest.class, "email", emailOfLength(256), Size.class)),
                lengths(UpdateAdminUserRequest.class, "password", 8, 128),
                maxLength(UpdateAdminUserRequest.class, "displayName", 100),
                required(AssignRoleRequest.class, "role"),
                required(BootstrapAdminRequest.class, "usernameOrEmail"),
                required(BootstrapAdminRequest.class, "secretKey"),
                required(BanUserRequest.class, "reason"),
                maxLength(BanUserRequest.class, "reason", 255)
        ).flatMap(stream -> stream);
    }
}
