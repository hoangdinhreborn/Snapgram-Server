package com.example.auth.service.auth;

import com.example.auth.dto.auth.AuthResponse;
import com.example.auth.dto.auth.RegisterRequest;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import com.example.auth.exception.DuplicateUserException;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.UUID;

import static com.example.auth.service.auth.AuthTokenTestSupport.assertFullTokens;
import static com.example.auth.service.auth.AuthTokenTestSupport.stubTokenMetadata;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceRegisterTest {
    private static final UUID USER_ID = UUID.fromString("39965317-341c-49fb-b232-e2720e135764");
    private static final String EMAIL = "maya@example.com";
    private static final String PASSWORD = "saffron-orchid-76";
    private static final List<String> ROLES = List.of("USER");
    private static final List<String> PERMISSIONS = List.of("profile:read");

    @Mock private AuthUserRepository userRepository;
    @Mock private AuthRefreshTokenRepository refreshTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private RoleService roleService;
    @Mock private PasswordEncoder passwordEncoder;

    @InjectMocks private AuthService authService;

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "Maya Nguyen")
    void registerSavesEncodedUserAssignsRoleAndIssuesTokens(String displayName) {
        RegisterRequest request = registration(displayName);
        when(passwordEncoder.encode(PASSWORD)).thenReturn("encoded-password");
        when(userRepository.save(any(AuthUser.class))).thenAnswer(invocation -> {
            AuthUser saved = invocation.getArgument(0);
            saved.setId(USER_ID);
            return saved;
        });
        stubRoles(ROLES);
        when(jwtService.generateAccessToken(argThat(saved -> USER_ID.equals(saved.getId())),
                eq(ROLES), eq(PERMISSIONS))).thenReturn("access-token");
        when(jwtService.generateRefreshToken(argThat(saved -> USER_ID.equals(saved.getId()))))
                .thenReturn("refresh-token");
        stubTokenMetadata(jwtService);

        AuthResponse response = authService.register(request);

        ArgumentCaptor<AuthUser> savedUser = ArgumentCaptor.forClass(AuthUser.class);
        var order = inOrder(userRepository, roleService, jwtService);
        order.verify(userRepository).save(savedUser.capture());
        order.verify(roleService).assignRole(USER_ID, "USER");
        order.verify(jwtService).generateAccessToken(savedUser.getValue(), ROLES, PERMISSIONS);
        AuthUser saved = savedUser.getValue();
        assertThat(saved.getUsername()).isEqualTo("maya");
        assertThat(saved.getEmail()).isEqualTo(EMAIL);
        assertThat(saved.getDisplayName()).isEqualTo(displayName == null ? "maya" : displayName);
        assertThat(saved.getPasswordHash()).isEqualTo("encoded-password");
        assertThat(saved.getRole()).isEqualTo(Role.USER);
        assertThat(saved.isPrivateAccount()).isFalse();
        assertThat(saved.isTwoFaEnabled()).isFalse();
        assertThat(saved.isEmailVerified()).isFalse();
        assertThat(saved.isShowActivityStatus()).isTrue();
        assertThat(response.getUser().getDisplayName()).isEqualTo(saved.getDisplayName());
        assertThat(response.getUser().getRole()).isEqualTo("USER");
        assertFullTokens(response, USER_ID, refreshTokenRepository);
    }

    @Test
    void registerRejectsDuplicateUsernameBeforeCheckingEmail() {
        when(userRepository.existsByUsername("maya")).thenReturn(true);

        assertThatThrownBy(() -> authService.register(registration(null)))
                .isInstanceOf(DuplicateUserException.class)
                .hasMessage("Username already exists: maya");

        verify(userRepository, never()).existsByEmail(EMAIL);
        verify(userRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder, roleService, jwtService, refreshTokenRepository);
    }

    @Test
    void registerRejectsDuplicateEmail() {
        when(userRepository.existsByEmail(EMAIL)).thenReturn(true);

        assertThatThrownBy(() -> authService.register(registration(null)))
                .isInstanceOf(DuplicateUserException.class)
                .hasMessage("Email already registered: " + EMAIL);

        verify(userRepository).existsByUsername("maya");
        verify(userRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder, roleService, jwtService, refreshTokenRepository);
    }

    private RegisterRequest registration(String displayName) {
        RegisterRequest request = new RegisterRequest();
        request.setUsername("maya");
        request.setEmail(EMAIL);
        request.setPassword(PASSWORD);
        request.setDisplayName(displayName);
        return request;
    }

    private void stubRoles(List<String> roles) {
        when(roleService.getUserRoles(USER_ID)).thenReturn(roles);
        when(roleService.getUserPermissions(USER_ID)).thenReturn(PERMISSIONS);
    }
}
