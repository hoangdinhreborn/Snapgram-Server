package com.example.auth.service.auth;

import com.example.auth.dto.auth.LoginRequest;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;
import com.example.auth.exception.AccountLockedException;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.RoleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static com.example.auth.service.auth.AuthTestData.passwordLoginRequest;
import static com.example.auth.service.auth.AuthTestData.passwordLoginUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceAdminLoginTest {

    @Mock private AuthUserRepository userRepository;
    @Mock private AuthRefreshTokenRepository refreshTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private RoleService roleService;
    @Mock private PasswordEncoder passwordEncoder;

    @InjectMocks private AuthService authService;

    private AuthUser testUser;
    private LoginRequest loginRequest;

    @BeforeEach
    void setUp() {
        testUser = passwordLoginUser();
        loginRequest = passwordLoginRequest();
    }

    @Test
    @DisplayName("Admin login attempt 3 with wrong password should lock account and throw AccountLockedException")
    void adminLoginThirdFailedAttempt_ShouldLockAccount() {
        testUser.setRole(Role.ADMIN);
        testUser.setFailedLoginAttempts(2);

        when(userRepository.findByEmail("test@example.com")).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches("wrong_password", "hashed_password")).thenReturn(false);

        assertThatThrownBy(() -> authService.adminLogin(loginRequest))
                .isInstanceOf(AccountLockedException.class)
                .satisfies(ex -> {
                    AccountLockedException ale = (AccountLockedException) ex;
                    assertThat(ale.getRetryAfterSeconds()).isEqualTo(900L);
                });

        assertThat(testUser.getFailedLoginAttempts()).isEqualTo(3);
        assertThat(testUser.getLockedUntil()).isNotNull();
        verify(userRepository).save(testUser);
    }

    @Test
    void adminLoginRecordsFirstAndSecondIncorrectPasswords() {
        when(userRepository.findByEmail(loginRequest.getEmail())).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches(loginRequest.getPassword(), testUser.getPasswordHash())).thenReturn(false);

        assertThatThrownBy(() -> authService.adminLogin(loginRequest))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid email or password");
        assertThat(testUser.getFailedLoginAttempts()).isEqualTo(1);
        assertThat(testUser.getLockedUntil()).isNull();
        verify(userRepository).save(testUser);

        assertThatThrownBy(() -> authService.adminLogin(loginRequest))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid email or password");
        assertThat(testUser.getFailedLoginAttempts()).isEqualTo(2);
        assertThat(testUser.getLockedUntil()).isNull();
        verify(userRepository, times(2)).save(testUser);
        verifyNoInteractions(roleService, jwtService, refreshTokenRepository);
    }

    @Test
    void adminLoginRejectsLockedAccountBeforePasswordOrRoleChecks() {
        testUser.setLockedUntil(Instant.now().plus(Duration.ofMinutes(5)));
        testUser.setFailedLoginAttempts(3);
        when(userRepository.findByEmail(loginRequest.getEmail())).thenReturn(Optional.of(testUser));

        assertThatThrownBy(() -> authService.adminLogin(loginRequest))
                .isInstanceOfSatisfying(AccountLockedException.class, exception ->
                        assertThat(exception.getRetryAfterSeconds()).isPositive().isLessThanOrEqualTo(300L))
                .hasMessageContaining("Account is temporarily locked");

        assertThat(testUser.getFailedLoginAttempts()).isEqualTo(3);
        verify(userRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder, roleService, jwtService, refreshTokenRepository);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void adminLoginRejectsMissingStaffRole(boolean hasUserRole) {
        stubCorrectPassword();
        testUser.setRole(Role.ADMIN);
        when(roleService.getUserRoles(testUser.getId())).thenReturn(hasUserRole ? List.of("user") : List.of());

        assertThatThrownBy(() -> authService.adminLogin(loginRequest))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Access denied: You do not have permission to access the admin portal");

        verifyNoInteractions(jwtService, refreshTokenRepository);
    }

    private void stubCorrectPassword() {
        loginRequest.setPassword("correct_password");
        when(userRepository.findByEmail(loginRequest.getEmail())).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches(loginRequest.getPassword(), testUser.getPasswordHash())).thenReturn(true);
    }
}
