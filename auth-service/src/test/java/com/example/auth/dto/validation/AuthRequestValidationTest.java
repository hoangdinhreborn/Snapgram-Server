package com.example.auth.dto.validation;

import com.example.auth.dto.auth.ChangeEmailRequest;
import com.example.auth.dto.auth.ChangePasswordRequest;
import com.example.auth.dto.auth.ForgotPasswordRequest;
import com.example.auth.dto.auth.LoginRequest;
import com.example.auth.dto.auth.RefreshTokenRequest;
import com.example.auth.dto.auth.RegisterRequest;
import com.example.auth.dto.auth.ResetPasswordRequest;
import com.example.auth.dto.auth.TwoFaEnableRequest;
import com.example.auth.dto.auth.TwoFaLoginRequest;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static com.example.auth.dto.validation.DtoValidation.*;

class AuthRequestValidationTest {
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
                Arguments.of(RegisterRequest.class, "{\"username\":\"a.b\",\"email\":\"maya@example.test\",\"password\":\"pass1234\"}"),
                Arguments.of(LoginRequest.class, "{\"email\":\"maya@example.test\",\"password\":\"password\"}"),
                Arguments.of(ForgotPasswordRequest.class, "{\"email\":\"maya@example.test\"}"),
                Arguments.of(ChangeEmailRequest.class, "{\"newEmail\":\"next@example.test\",\"currentPassword\":\"password\"}"),
                Arguments.of(ChangePasswordRequest.class, "{\"currentPassword\":\"previous\",\"newPassword\":\"newvalue\"}"),
                Arguments.of(ResetPasswordRequest.class, "{\"token\":\"reset-token\",\"newPassword\":\"newvalue\"}"),
                Arguments.of(RefreshTokenRequest.class, "{\"refreshToken\":\"refresh-token\"}"),
                Arguments.of(TwoFaEnableRequest.class, "{\"totpCode\":\"012345\"}"),
                Arguments.of(TwoFaLoginRequest.class, "{\"tempToken\":\"temp-token\"}")
        );
    }

    private static Stream<Arguments> propertyCases() {
        return Stream.of(
                required(RegisterRequest.class, "username", Size.class, Pattern.class),
                lengths(RegisterRequest.class, "username", 3, 50),
                Stream.of(test(RegisterRequest.class, "username", "bad name", Pattern.class)),
                requiredEmail(RegisterRequest.class, "email"),
                Stream.of(test(RegisterRequest.class, "email", "invalid-address", Email.class)),
                Stream.of(test(RegisterRequest.class, "email", emailOfLength(255))),
                Stream.of(test(RegisterRequest.class, "email", emailOfLength(256), Size.class)),
                required(RegisterRequest.class, "password", Size.class),
                lengths(RegisterRequest.class, "password", 8, 128),
                maxLength(RegisterRequest.class, "displayName", 100),
                requiredEmail(LoginRequest.class, "email"),
                Stream.of(test(LoginRequest.class, "email", "invalid-address", Email.class)),
                required(LoginRequest.class, "password"),
                requiredEmail(ForgotPasswordRequest.class, "email"),
                Stream.of(test(ForgotPasswordRequest.class, "email", "invalid-address", Email.class)),
                requiredEmail(ChangeEmailRequest.class, "newEmail"),
                Stream.of(test(ChangeEmailRequest.class, "newEmail", "invalid-address", Email.class)),
                required(ChangeEmailRequest.class, "currentPassword"),
                required(ChangePasswordRequest.class, "currentPassword"),
                required(ChangePasswordRequest.class, "newPassword", Size.class),
                lengths(ChangePasswordRequest.class, "newPassword", 8, 128),
                required(ResetPasswordRequest.class, "token"),
                required(ResetPasswordRequest.class, "newPassword", Size.class),
                lengths(ResetPasswordRequest.class, "newPassword", 8, 128),
                required(RefreshTokenRequest.class, "refreshToken"),
                required(TwoFaEnableRequest.class, "totpCode", Pattern.class),
                Stream.of(test(TwoFaEnableRequest.class, "totpCode", "000000")),
                Stream.of(test(TwoFaEnableRequest.class, "totpCode", "12345", Pattern.class)),
                Stream.of(test(TwoFaEnableRequest.class, "totpCode", "1234567", Pattern.class)),
                Stream.of(test(TwoFaEnableRequest.class, "totpCode", "12a456", Pattern.class)),
                required(TwoFaLoginRequest.class, "tempToken"),
                Stream.of(test(TwoFaLoginRequest.class, "totpCode", null)),
                Stream.of(test(TwoFaLoginRequest.class, "totpCode", "012345")),
                Stream.of(test(TwoFaLoginRequest.class, "totpCode", "12345", Pattern.class)),
                Stream.of(test(TwoFaLoginRequest.class, "totpCode", "1234567", Pattern.class)),
                Stream.of(test(TwoFaLoginRequest.class, "totpCode", "12a456", Pattern.class))
        ).flatMap(stream -> stream);
    }
}
