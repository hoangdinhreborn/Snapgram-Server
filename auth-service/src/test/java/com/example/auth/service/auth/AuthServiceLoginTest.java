package com.example.auth.service.auth;

import com.example.auth.dto.auth.AuthResponse;
import com.example.auth.dto.auth.LoginRequest;
import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.entity.AuthUser;
import com.example.auth.exception.AccountBannedException;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.repository.AuthRefreshTokenRepository;
import com.example.auth.repository.AuthUserRepository;
import com.example.auth.security.JwtService;
import com.example.auth.service.AuthService;
import com.example.auth.service.RoleService;
import com.example.auth.service.TwoFaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
class AuthServiceLoginTest {

    @Mock private AuthUserRepository userRepository;
    @Mock private AuthRefreshTokenRepository refreshTokenRepository;
    @Mock private JwtService jwtService;
    @Mock private RoleService roleService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private TwoFaService twoFaService;

    @InjectMocks private AuthService authService;

    private AuthUser testUser;
    private LoginRequest loginRequest;

    @BeforeEach
    void setUp() {
        testUser = passwordLoginUser();
        loginRequest = passwordLoginRequest();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unknownEmailIsRejectedWithoutCheckingPassword(boolean admin) {
        when(userRepository.findByEmail(loginRequest.getEmail())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> login(admin))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid email or password");

        verify(userRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder, roleService, jwtService, refreshTokenRepository);
    }

    @ParameterizedTest
    @CsvSource({"false,", "false,Spam reports", "true,", "true,Spam reports"})
    void loginRejectsBannedUserRegardlessOfWhetherReasonIsSet(boolean admin, String reason) {
        stubCorrectPassword();
        testUser.setBanned(true);
        testUser.setBanReason(reason);
        testUser.setFailedLoginAttempts(1);
        if (admin) {
            when(roleService.getUserRoles(testUser.getId())).thenReturn(List.of("ADMIN"));
        }

        assertThatThrownBy(() -> login(admin))
                .isInstanceOf(AccountBannedException.class)
                .hasMessage(reason == null ? "Account has been banned" : "Account has been banned: " + reason);

        assertThat(testUser.getFailedLoginAttempts()).isEqualTo(1);
        verify(userRepository, never()).save(any());
        verifyNoInteractions(jwtService, refreshTokenRepository);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void successfulLoginIssuesExpectedTokensAndClearsExistingFailures(boolean admin) {
        stubCorrectPassword();
        testUser.setFailedLoginAttempts(2);
        List<String> roles = admin ? List.of("user", "MODERATOR") : List.of("USER");
        List<String> permissions = admin ? List.of("users:moderate") : List.of("profile:read");
        when(roleService.getUserRoles(testUser.getId())).thenReturn(roles);
        when(roleService.getUserPermissions(testUser.getId())).thenReturn(permissions);
        if (admin) {
            when(jwtService.generateAdminAccessToken(testUser, roles, permissions)).thenReturn("admin-access");
        } else {
            when(jwtService.generateAccessToken(testUser, roles, permissions)).thenReturn("user-access");
        }
        String access = admin ? "admin-access" : "user-access";
        when(jwtService.getExpiration(access)).thenReturn(Instant.now().plusSeconds(300));
        when(jwtService.generateRefreshToken(testUser)).thenReturn("refresh-token");
        when(jwtService.getJti("refresh-token")).thenReturn("refresh-jti");
        Instant refreshExpiration = Instant.now().plus(Duration.ofDays(7));
        when(jwtService.getExpiration("refresh-token")).thenReturn(refreshExpiration);

        AuthResponse response = login(admin);

        assertThat(testUser.getFailedLoginAttempts()).isZero();
        assertThat(testUser.getLockedUntil()).isNull();
        verify(userRepository).save(testUser);
        assertThat(response.getAccessToken()).isEqualTo(access);
        assertThat(response.getRefreshToken()).isEqualTo("refresh-token");
        assertThat(response.getUser().getId()).isEqualTo(testUser.getId().toString());
        ArgumentCaptor<AuthRefreshToken> saved = ArgumentCaptor.forClass(AuthRefreshToken.class);
        verify(refreshTokenRepository).save(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(testUser.getId());
        assertThat(saved.getValue().getJti()).isEqualTo("refresh-jti");
        assertThat(saved.getValue().getExpiresAt()).isEqualTo(refreshExpiration);
        if (admin) {
            verify(jwtService, never()).generateAccessToken(testUser, roles, permissions);
        } else {
            verify(jwtService, never()).generateAdminAccessToken(testUser, roles, permissions);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void twoFaLoginReturnsOnlyTemporaryToken(boolean admin) {
        stubCorrectPassword();
        testUser.setTwoFaEnabled(true);
        if (admin) {
            when(roleService.getUserRoles(testUser.getId())).thenReturn(List.of("ADMIN"));
        }
        when(jwtService.generateTempToken(testUser)).thenReturn("pending-2fa-token");

        AuthResponse response = login(admin);

        assertThat(response.getRequiresTwoFa()).isTrue();
        assertThat(response.getTempToken()).isEqualTo("pending-2fa-token");
        assertThat(response.getAccessToken()).isNull();
        assertThat(response.getRefreshToken()).isNull();
        verify(jwtService).generateTempToken(testUser);
        verifyNoMoreInteractions(jwtService);
        verifyNoInteractions(refreshTokenRepository, twoFaService);
    }

    private void stubCorrectPassword() {
        loginRequest.setPassword("correct_password");
        when(userRepository.findByEmail(loginRequest.getEmail())).thenReturn(Optional.of(testUser));
        when(passwordEncoder.matches(loginRequest.getPassword(), testUser.getPasswordHash())).thenReturn(true);
    }

    private AuthResponse login(boolean admin) {
        return admin ? authService.adminLogin(loginRequest) : authService.login(loginRequest);
    }
}
