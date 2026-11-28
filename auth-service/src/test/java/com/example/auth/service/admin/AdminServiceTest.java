package com.example.auth.service.admin;

import com.example.auth.dto.admin.CreateAdminUserRequest;
import com.example.auth.dto.admin.UpdateAdminUserRequest;
import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import com.example.auth.exception.DuplicateUserException;
import com.example.auth.exception.UserNotFoundException;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.repository.AuthUserRoleRepository;
import com.example.auth.service.AdminService;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminServiceTest {
    private static final UUID ID = UUID.fromString("b540869b-eb18-49ae-93ec-c9b1debfffeb");
    private static final UUID ADMIN = UUID.fromString("4a7c6be9-a7a1-4a90-8dd9-f11fe94497fb");
    private static final String EMAIL = "maya@example.com";
    private static final String NEW_EMAIL = "new@example.com";
    private static final String RAW_PASSWORD = "new-strong-password";
    private static final String NEW_HASH = "new-password-hash";
    private static final String SECRET = "unit-test-bootstrap-secret";

    @Mock private AuthUserRepository users;
    @Mock private AuthRefreshTokenRepository refreshTokens;
    @Mock private RoleService roles;
    @Mock private AuthUserRoleRepository assignments;
    @Mock private PasswordEncoder encoder;
    @InjectMocks private AdminService service;

    private AuthUser user;

    @BeforeEach
    void setUp() {
        user = new AuthUser();
        user.setId(ID);
        user.setUsername("maya");
        user.setEmail(EMAIL);
        user.setDisplayName("Maya");
        user.setPasswordHash("old-hash");
    }

    @Test
    void getsAccountWithRoleFallbackAndDynamicRoles() {
        givenUser();
        user.setRole(null);
        user.setPrivateAccount(true);
        when(roles.getUserRoles(ID)).thenReturn(List.of("USER", "SUPPORT"));

        var result = service.getUser(ID);

        assertThat(result.getId()).isEqualTo(ID);
        assertThat(result.getEmail()).isEqualTo(EMAIL);
        assertThat(result.getRole()).isEqualTo("USER");
        assertThat(result.getRoles()).containsExactly("USER", "SUPPORT");
        assertThat(result.isPrivateAccount()).isTrue();
    }

    @Test
    void rejectsBanningOrDeletingYourOwnAccount() {
        assertThatThrownBy(() -> service.banUser(ID, ID, "spam"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Cannot ban yourself");
        assertThatThrownBy(() -> service.deleteUser(ID, ID)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Cannot delete your own admin account");

        verifyNoInteractions(users, refreshTokens);
    }

    @Test
    void missingAccountsAreReportedBeforeMutation() {
        assertMissing(() -> service.getUser(ID));
        assertMissing(() -> service.banUser(ADMIN, ID, "spam"));
        assertMissing(() -> service.unbanUser(ID));
        assertMissing(() -> service.deleteUser(ADMIN, ID));
        assertMissing(() -> service.updateUser(ID, new UpdateAdminUserRequest()));
        assertMissing(() -> service.assignRole(ID, "SUPPORT"));
        assertMissing(() -> service.removeRole(ID, "SUPPORT"));
        assertMissing(() -> service.syncUserRoles(ID, List.of("SUPPORT")));

        verify(users, never()).save(any());
        verify(users, never()).delete(any(AuthUser.class));
        verifyNoInteractions(roles, refreshTokens, encoder);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void banningPersistsReasonAndRevokesOnlyExistingSessions(boolean activeSession) {
        givenUser();
        echoSavedUser();
        AuthRefreshToken token = new AuthRefreshToken();
        var active = activeSession ? List.of(token) : List.<AuthRefreshToken>of();
        when(refreshTokens.findAllByUserIdAndRevokedAtIsNull(ID)).thenReturn(active);
        Instant before = Instant.now();

        var result = service.banUser(activeSession ? ADMIN : null, ID, "Repeated spam");

        Instant after = Instant.now();
        assertThat(result.isBanned()).isTrue();
        assertThat(result.getBanReason()).isEqualTo("Repeated spam");
        assertThat(result.getBannedAt()).isBetween(before, after);
        verify(users).save(user);
        if (activeSession) {
            assertThat(token.getRevokedAt()).isBetween(before, after);
            verify(refreshTokens).saveAll(active);
        } else {
            verify(refreshTokens, never()).saveAll(any());
        }
    }

    @Test
    void unbanningClearsTheFlagTimestampAndReason() {
        givenUser();
        echoSavedUser();
        user.setBanned(true);
        user.setBannedAt(Instant.now());
        user.setBanReason("spam");

        var result = service.unbanUser(ID);

        assertThat(result.isBanned()).isFalse();
        assertThat(result.getBannedAt()).isNull();
        assertThat(result.getBanReason()).isNull();
        verify(users).save(user);
        verifyNoInteractions(refreshTokens);
    }

    @Test
    void delegatesRoleAssignmentRemovalAndSyncAndReturnsAccount() {
        givenUser();
        when(users.existsById(ID)).thenReturn(true);

        assertThat(service.assignRole(ID, "support").getId()).isEqualTo(ID);
        assertThat(service.removeRole(ID, "support").getId()).isEqualTo(ID);
        List<String> newRoles = List.of("USER", "MODERATOR");
        assertThat(service.syncUserRoles(ID, newRoles).getId()).isEqualTo(ID);

        var order = inOrder(roles);
        order.verify(roles).assignRole(ID, "SUPPORT");
        order.verify(roles).removeRole(ID, "SUPPORT");
        order.verify(roles).syncUserRoles(ID, newRoles);
    }

    @Test
    void createsUserWithEncodedPasswordAndOnlyValidExtraRoles() {
        var request = createRequest();
        request.setDisplayName("Maya Nguyen");
        request.setEmailVerified(true);
        request.setRoles(Arrays.asList(null, " ", " user ", " support "));
        when(encoder.encode(RAW_PASSWORD)).thenReturn(NEW_HASH);
        when(users.save(any(AuthUser.class))).thenAnswer(call -> {
            AuthUser saved = call.getArgument(0);
            saved.setId(ID);
            return saved;
        });
        givenUser();

        service.createUser(request);

        var saved = ArgumentCaptor.forClass(AuthUser.class);
        verify(users).save(saved.capture());
        assertThat(saved.getValue().getUsername()).isEqualTo("maya");
        assertThat(saved.getValue().getEmail()).isEqualTo(EMAIL);
        assertThat(saved.getValue().getDisplayName()).isEqualTo("Maya Nguyen");
        assertThat(saved.getValue().getPasswordHash()).isEqualTo(NEW_HASH);
        assertThat(saved.getValue().isEmailVerified()).isTrue();
        assertThat(saved.getValue().getRole()).isEqualTo(Role.USER);
        verify(roles).assignRole(ID, "USER");
        verify(roles).assignRole(ID, "SUPPORT");
        verify(roles, times(2)).assignRole(eq(ID), anyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = " ")
    void defaultsAbsentOrBlankDisplayNameAndAppliesOnlyUserRole(String displayName) {
        var request = createRequest();
        request.setDisplayName(displayName);
        when(encoder.encode(RAW_PASSWORD)).thenReturn(NEW_HASH);
        when(users.save(any(AuthUser.class))).thenAnswer(call -> {
            AuthUser saved = call.getArgument(0);
            saved.setId(ID);
            return saved;
        });
        givenUser();

        service.createUser(request);

        var saved = ArgumentCaptor.forClass(AuthUser.class);
        verify(users).save(saved.capture());
        assertThat(saved.getValue().getDisplayName()).isEqualTo("maya");
        assertThat(saved.getValue().isEmailVerified()).isFalse();
        verify(roles).assignRole(ID, "USER");
        verify(roles, times(1)).assignRole(eq(ID), anyString());
    }

    @Test
    void rejectsDuplicateUsernameOrEmailBeforeCreatingAccount() {
        var request = createRequest();
        when(users.existsByUsername("maya")).thenReturn(true, false);
        assertThatThrownBy(() -> service.createUser(request))
                .isInstanceOf(DuplicateUserException.class).hasMessage("Username already exists");
        verify(users, never()).existsByEmail(anyString());

        when(users.existsByEmail(EMAIL)).thenReturn(true);
        assertThatThrownBy(() -> service.createUser(request))
                .isInstanceOf(DuplicateUserException.class).hasMessage("Email already exists");

        verify(users, never()).save(any());
        verifyNoInteractions(encoder, roles);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void updatesProfileAndRolesAndRevokesSessionsWhenPasswordChanges(boolean activeSession) {
        givenUser();
        echoSavedUser();
        when(encoder.encode(RAW_PASSWORD)).thenReturn(NEW_HASH);
        AuthRefreshToken token = new AuthRefreshToken();
        var active = activeSession ? List.of(token) : List.<AuthRefreshToken>of();
        when(refreshTokens.findAllByUserIdAndRevokedAtIsNull(ID)).thenReturn(active);
        List<String> newRoles = List.of("SUPPORT");
        var request = UpdateAdminUserRequest.builder().email(NEW_EMAIL).displayName("New name")
                .emailVerified(true).password(RAW_PASSWORD).roles(newRoles).build();

        var result = service.updateUser(ID, request);

        assertThat(result.getEmail()).isEqualTo(NEW_EMAIL);
        assertThat(result.getDisplayName()).isEqualTo("New name");
        assertThat(result.isEmailVerified()).isTrue();
        assertThat(user.getPasswordHash()).isEqualTo(NEW_HASH);
        verify(roles).syncUserRoles(ID, newRoles);
        verify(users).save(user);
        if (activeSession) {
            assertThat(token.getRevokedAt()).isNotNull();
            verify(refreshTokens).saveAll(active);
        } else {
            verify(refreshTokens, never()).saveAll(any());
        }
    }

    @ParameterizedTest
    @CsvSource({" , , false", "' ', ' ', true", "MAYA@EXAMPLE.COM, , true"})
    void ignoresUnchangedOrBlankEmailAndOmittedPassword(String email, String password, boolean emptyRoles) {
        givenUser();
        echoSavedUser();
        var request = UpdateAdminUserRequest.builder().email(email).password(password)
                .roles(emptyRoles ? List.of() : null).build();

        var result = service.updateUser(ID, request);

        assertThat(result.getEmail()).isEqualTo(EMAIL);
        assertThat(result.getDisplayName()).isEqualTo("Maya");
        assertThat(user.getPasswordHash()).isEqualTo("old-hash");
        verify(users, never()).existsByEmail(anyString());
        verify(roles, never()).syncUserRoles(any(), any());
        verifyNoInteractions(encoder, refreshTokens);
    }

    @Test
    void rejectsDuplicateEmailOnUpdateBeforeApplyingOtherChanges() {
        givenUser();
        when(users.existsByEmail(NEW_EMAIL)).thenReturn(true);
        var request = UpdateAdminUserRequest.builder().email(NEW_EMAIL).displayName("Changed").build();

        assertThatThrownBy(() -> service.updateUser(ID, request))
                .isInstanceOf(DuplicateUserException.class).hasMessage("Email already exists");

        assertThat(user.getDisplayName()).isEqualTo("Maya");
        verify(users, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletesAccountAfterRevokingAnyActiveSessions(boolean activeSession) {
        givenUser();
        var token = new AuthRefreshToken();
        var active = activeSession ? List.of(token) : List.<AuthRefreshToken>of();
        when(refreshTokens.findAllByUserIdAndRevokedAtIsNull(ID)).thenReturn(active);

        service.deleteUser(activeSession ? ADMIN : null, ID);

        var order = inOrder(users, refreshTokens);
        order.verify(refreshTokens).findAllByUserIdAndRevokedAtIsNull(ID);
        if (activeSession) {
            assertThat(token.getRevokedAt()).isNotNull();
            order.verify(refreshTokens).saveAll(active);
        } else {
            verify(refreshTokens, never()).saveAll(any());
        }
        order.verify(users).delete(user);
    }

    @Test
    void bootstrapRejectsIncorrectSecretBeforeAccountLookup() {
        ReflectionTestUtils.setField(service, "bootstrapSecret", SECRET);

        assertThatThrownBy(() -> service.bootstrapAdmin("maya", "wrong"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid bootstrap secret key");

        verifyNoInteractions(users, roles);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bootstrapCanSelectAccountByUsernameOrEmail(boolean usernameMatch) {
        ReflectionTestUtils.setField(service, "bootstrapSecret", SECRET);
        String login = usernameMatch ? "maya" : EMAIL;
        if (usernameMatch) {
            when(users.findByUsername(login)).thenReturn(Optional.of(user));
        } else {
            when(users.findByEmail(login)).thenReturn(Optional.of(user));
        }

        var result = service.bootstrapAdmin(login, SECRET);

        assertThat(result.getId()).isEqualTo(ID);
        verify(roles).makeAdmin(ID);
        if (usernameMatch) {
            verify(users, never()).findByEmail(anyString());
        }
    }

    @Test
    void bootstrapReportsUnknownAccountAfterBothLookups() {
        ReflectionTestUtils.setField(service, "bootstrapSecret", SECRET);

        assertThatThrownBy(() -> service.bootstrapAdmin("unknown", SECRET))
                .isInstanceOf(UserNotFoundException.class).hasMessage("User not found with username/email: unknown");

        verify(users).findByUsername("unknown");
        verify(users).findByEmail("unknown");
        verifyNoInteractions(roles);
    }

    private void givenUser() {
        when(users.findById(ID)).thenReturn(Optional.of(user));
    }

    private void echoSavedUser() {
        when(users.save(user)).thenReturn(user);
    }

    private static CreateAdminUserRequest createRequest() {
        return CreateAdminUserRequest.builder().username("maya").email(EMAIL).password(RAW_PASSWORD).build();
    }

    private static void assertMissing(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOf(UserNotFoundException.class).hasMessage("User not found: " + ID);
    }
}
