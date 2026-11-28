package com.example.auth.dto.validation;

import com.example.auth.dto.user.ActivityStatusRequest;
import com.example.auth.dto.user.BatchUserRequest;
import com.example.auth.dto.user.NoteRequest;
import com.example.auth.dto.user.PrivacySettingRequest;
import com.example.auth.dto.user.UpdateProfileRequest;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static com.example.auth.dto.validation.DtoValidation.*;

class UserRequestValidationTest {
    private static final UUID USER_ID = UUID.fromString("09204082-56e0-4fbc-a141-eaab9c712537");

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
                Arguments.of(ActivityStatusRequest.class, "{\"showActivityStatus\":false}"),
                Arguments.of(PrivacySettingRequest.class, "{\"privateAccount\":false}"),
                Arguments.of(BatchUserRequest.class, "{\"userIds\":[\"09204082-56e0-4fbc-a141-eaab9c712537\"]}"),
                Arguments.of(NoteRequest.class, "{\"content\":\"a\"}"),
                Arguments.of(UpdateProfileRequest.class, "{}")
        );
    }

    private static Stream<Arguments> propertyCases() {
        return Stream.of(
                Stream.of(test(ActivityStatusRequest.class, "showActivityStatus", null, NotNull.class)),
                Stream.of(test(ActivityStatusRequest.class, "showActivityStatus", true)),
                Stream.of(test(ActivityStatusRequest.class, "showActivityStatus", false)),
                Stream.of(test(PrivacySettingRequest.class, "privateAccount", null, NotNull.class)),
                Stream.of(test(PrivacySettingRequest.class, "privateAccount", true)),
                Stream.of(test(PrivacySettingRequest.class, "privateAccount", false)),
                Stream.of(test(BatchUserRequest.class, "userIds", null, NotEmpty.class)),
                Stream.of(test(BatchUserRequest.class, "userIds", List.of(), NotEmpty.class)),
                Stream.of(test(BatchUserRequest.class, "userIds", List.of(USER_ID))),
                Stream.of(test(BatchUserRequest.class, "userIds", Collections.singletonList(null))),
                Stream.of(test(BatchUserRequest.class, "userIds", Collections.nCopies(100, USER_ID))),
                Stream.of(test(BatchUserRequest.class, "userIds", Collections.nCopies(101, USER_ID), Size.class)),
                required(NoteRequest.class, "content"),
                maxLength(NoteRequest.class, "content", 60),
                maxLength(UpdateProfileRequest.class, "displayName", 100),
                maxLength(UpdateProfileRequest.class, "avatarUrl", 500),
                maxLength(UpdateProfileRequest.class, "bio", 500),
                Stream.of(test(UpdateProfileRequest.class, "website", null)),
                Stream.of(test(UpdateProfileRequest.class, "website", "")),
                Stream.of(test(UpdateProfileRequest.class, "website", "http://example.test")),
                Stream.of(test(UpdateProfileRequest.class, "website", "https://example.test")),
                Stream.of(test(UpdateProfileRequest.class, "website", "https://" + "a".repeat(492))),
                Stream.of(test(UpdateProfileRequest.class, "website", "https://" + "a".repeat(493), Size.class)),
                Stream.of(test(UpdateProfileRequest.class, "website", "ftp://example.test", Pattern.class)),
                Stream.of(test(UpdateProfileRequest.class, "website", "https://", Pattern.class)),
                maxLength(UpdateProfileRequest.class, "pronouns", 50),
                maxLength(UpdateProfileRequest.class, "category", 100)
        ).flatMap(stream -> stream);
    }
}
