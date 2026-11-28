package com.example.auth.dto.validation;

import com.example.auth.dto.rbac.CreateRoleRequest;
import com.example.auth.dto.rbac.SetRolePermissionsRequest;
import com.example.auth.dto.rbac.SyncUserRolesRequest;
import com.example.auth.dto.rbac.UpdateRoleRequest;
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

class RbacRequestValidationTest {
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
                Arguments.of(CreateRoleRequest.class, "{\"name\":\"OP\"}"),
                Arguments.of(UpdateRoleRequest.class, "{}"),
                Arguments.of(SetRolePermissionsRequest.class, "{\"permissionIds\":[]}"),
                Arguments.of(SyncUserRolesRequest.class, "{\"roles\":[\"USER\"]}")
        );
    }

    private static Stream<Arguments> propertyCases() {
        return Stream.of(
                required(CreateRoleRequest.class, "name", Size.class, Pattern.class),
                Stream.of(test(CreateRoleRequest.class, "name", "A", Size.class)),
                Stream.of(test(CreateRoleRequest.class, "name", "A1")),
                Stream.of(test(CreateRoleRequest.class, "name", "A".repeat(50))),
                Stream.of(test(CreateRoleRequest.class, "name", "A".repeat(51), Size.class)),
                Stream.of(test(CreateRoleRequest.class, "name", "lower_case", Pattern.class)),
                Stream.of(test(CreateRoleRequest.class, "name", "STAFF_1")),
                maxLength(CreateRoleRequest.class, "description", 255),
                Stream.of(test(UpdateRoleRequest.class, "name", null)),
                Stream.of(test(UpdateRoleRequest.class, "name", "", Pattern.class, Size.class)),
                Stream.of(test(UpdateRoleRequest.class, "name", "A", Size.class)),
                Stream.of(test(UpdateRoleRequest.class, "name", "A1")),
                Stream.of(test(UpdateRoleRequest.class, "name", "A".repeat(50))),
                Stream.of(test(UpdateRoleRequest.class, "name", "A".repeat(51), Size.class)),
                Stream.of(test(UpdateRoleRequest.class, "name", "lower_case", Pattern.class)),
                maxLength(UpdateRoleRequest.class, "description", 255),
                Stream.of(test(SetRolePermissionsRequest.class, "permissionIds", null, NotNull.class)),
                Stream.of(test(SetRolePermissionsRequest.class, "permissionIds", List.of())),
                Stream.of(test(SetRolePermissionsRequest.class, "permissionIds", List.of(USER_ID))),
                Stream.of(test(SyncUserRolesRequest.class, "roles", null, NotEmpty.class)),
                Stream.of(test(SyncUserRolesRequest.class, "roles", List.of(), NotEmpty.class)),
                Stream.of(test(SyncUserRolesRequest.class, "roles", List.of("USER", "SUPPORT"))),
                Stream.of(test(SyncUserRolesRequest.class, "roles", Collections.singletonList(null)))
        ).flatMap(stream -> stream);
    }
}
