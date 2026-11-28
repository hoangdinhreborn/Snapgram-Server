package com.example.auth.controller;

import com.example.auth.dto.auth.AuthResponse;
import com.example.auth.dto.user.UserMeResponse;
import com.example.auth.exception.AccountBannedException;
import com.example.auth.exception.AccountLockedException;
import com.example.auth.exception.DuplicateUserException;
import com.example.auth.exception.InvalidCredentialsException;
import com.example.auth.exception.InvalidTurnstileException;
import com.example.auth.exception.OAuthAuthenticationException;
import com.example.auth.service.AuthService;
import com.example.auth.service.EmailVerificationService;
import com.example.auth.service.PasswordResetService;
import com.example.auth.service.TurnstileVerificationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AuthController.class)
class AuthControllerWebTest extends ControllerWebTestSupport {
    private static final String CREDENTIALS = """
            {"email":"maya@example.com","password":"sample-password","cf-turnstile-response":"fixture-challenge"}
            """;
    private static final String REGISTRATION = """
            {"username":"maya","email":"maya@example.com","password":"sample-password","cf-turnstile-response":"fixture-challenge"}
            """;
    private static final String FACEBOOK = """
            {"code":"fixture-code","redirectUri":"https://example.com/callback"}
            """;

    @MockitoBean AuthService auth;
    @MockitoBean PasswordResetService resets;
    @MockitoBean EmailVerificationService emails;
    @MockitoBean TurnstileVerificationService turnstile;

    @Test
    void registersWithValidationProxyAddressAndSessionCookies() throws Exception {
        when(auth.register(any())).thenReturn(tokens());

        expectCookies(mvc.perform(jsonPost("/register", REGISTRATION)
                        .header("X-Forwarded-For", "198.51.100.4, 192.0.2.1"))
                .andExpect(status().isCreated()), false);

        var order = inOrder(turnstile, auth);
        order.verify(turnstile).verify("fixture-challenge", "signup", "198.51.100.4");
        order.verify(auth).register(argThat(request ->
                "maya".equals(request.getUsername()) && "maya@example.com".equals(request.getEmail())));
    }

    @ParameterizedTest
    @CsvSource({"/login, login, false", "/admin/login, admin_login, true"})
    void loginIssuesCookiesWithTheCorrectScope(String path, String action, boolean administrator) throws Exception {
        if (administrator) {
            when(auth.adminLogin(any())).thenReturn(tokens());
        } else {
            when(auth.login(any())).thenReturn(tokens());
        }

        expectCookies(mvc.perform(jsonPost(path, CREDENTIALS).header("X-Forwarded-For", " "))
                .andExpect(status().isOk()), administrator);

        verify(turnstile).verify("fixture-challenge", action, "127.0.0.1");
        if (administrator) {
            verify(auth).adminLogin(argThat(request -> "maya@example.com".equals(request.getEmail())));
        } else {
            verify(auth).login(argThat(request -> "maya@example.com".equals(request.getEmail())));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/login", "/admin/login", "/facebook"})
    void pendingTwoFactorResponseDoesNotIssueSessionCookies(String path) throws Exception {
        AuthResponse pending = AuthResponse.builder().requiresTwoFa(true).tempToken("fixture-temp").build();
        switch (path) {
            case "/login" -> when(auth.login(any())).thenReturn(pending);
            case "/admin/login" -> when(auth.adminLogin(any())).thenReturn(pending);
            case "/facebook" -> when(auth.loginWithFacebook(any())).thenReturn(pending);
            default -> throw new IllegalArgumentException(path);
        }

        mvc.perform(jsonPost(path, "/facebook".equals(path) ? FACEBOOK : CREDENTIALS))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requiresTwoFa").value(true))
                .andExpect(jsonPath("$.tempToken").value("fixture-temp"))
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void facebookBindsOAuthCodeAndMapsProviderError() throws Exception {
        when(auth.loginWithFacebook(any())).thenReturn(tokens())
                .thenThrow(new OAuthAuthenticationException("OAuth rejected"));

        expectCookies(mvc.perform(jsonPost("/facebook", FACEBOOK)).andExpect(status().isOk()), false);
        mvc.perform(jsonPost("/facebook", FACEBOOK)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("OAUTH_AUTHENTICATION_FAILED"));

        verify(auth, times(2)).loginWithFacebook(argThat(request -> "fixture-code".equals(request.getCode())
                && "https://example.com/callback".equals(request.getRedirectUri())));
    }

    @Test
    void completedTwoFactorLoginReturnsSessionCookies() throws Exception {
        when(auth.loginWith2Fa(any())).thenReturn(tokens());

        expectCookies(mvc.perform(jsonPost("/login/2fa",
                "{\"tempToken\":\"fixture-temp\",\"totpCode\":\"012345\"}")).andExpect(status().isOk()), false);

        verify(auth).loginWith2Fa(argThat(request -> "fixture-temp".equals(request.getTempToken())
                && "012345".equals(request.getTotpCode())));
    }

    @Test
    void refreshUsesCookieForMissingBodyAndPrefersExplicitBodyToken() throws Exception {
        when(auth.refreshToken(any())).thenReturn(tokens());
        Cookie refresh = new Cookie("refresh_token", "cookie-refresh");

        expectCookies(mvc.perform(post(AUTH + "/refresh").cookie(refresh)).andExpect(status().isOk()), false);
        expectCookies(mvc.perform(jsonPost("/refresh", "{\"refreshToken\":\" \"}").cookie(refresh))
                .andExpect(status().isOk()), false);
        expectCookies(mvc.perform(jsonPost("/refresh", "{\"refreshToken\":\"body-refresh\"}").cookie(refresh))
                .andExpect(status().isOk()), false);

        var order = inOrder(auth);
        order.verify(auth, times(2))
                .refreshToken(argThat(request -> "cookie-refresh".equals(request.getRefreshToken())));
        order.verify(auth).refreshToken(argThat(request -> "body-refresh".equals(request.getRefreshToken())));
    }

    @Test
    void refreshWithoutCredentialsMapsServiceRejection() throws Exception {
        when(auth.refreshToken(argThat(request -> request.getRefreshToken() == null)))
                .thenThrow(new InvalidCredentialsException("Invalid refresh token"));

        mvc.perform(post(AUTH + "/refresh")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void logoutPrefersBearerHeaderAndClearsAllFourCookieScopes() throws Exception {
        var result = mvc.perform(jsonPost("/logout", "{\"refreshToken\":\"body-refresh\"}")
                        .servletPath(AUTH + "/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer stale-access")
                        .cookie(new Cookie("admin_access_token", "cookie-admin")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.message").value("Logged out successfully"))
                .andExpect(cookie().maxAge("access_token", 0))
                .andExpect(cookie().maxAge("admin_access_token", 0))
                .andReturn();

        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE)).hasSize(4)
                .anySatisfy(value -> assertThat(value).startsWith("refresh_token=").contains("Path=/api/auth;", "Max-Age=0"))
                .anySatisfy(value -> assertThat(value).startsWith("refresh_token=").contains("Path=/;", "Max-Age=0"));
        verify(auth).logout(argThat(request -> "body-refresh".equals(request.getRefreshToken())), eq("stale-access"));
        verifyNoInteractions(jwt);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void logoutFallsBackToPreferredCookieWithoutRequiringAuthentication(boolean adminCookiePresent) throws Exception {
        var request = post(AUTH + "/logout").servletPath(AUTH + "/logout")
                .cookie(new Cookie("access_token", "cookie-access"), new Cookie("refresh_token", "cookie-refresh"));
        if (adminCookiePresent) {
            request.cookie(new Cookie("admin_access_token", "cookie-admin"));
        }

        mvc.perform(request).andExpect(status().isOk());

        verify(auth).logout(argThat(body -> "cookie-refresh".equals(body.getRefreshToken())),
                eq(adminCookiePresent ? "cookie-admin" : "cookie-access"));
        verifyNoInteractions(jwt);
    }

    @Test
    void verifyIsPublicAndDelegatesBearerTokenToServiceWithoutJwtFilter() throws Exception {
        when(auth.verifyToken("target-token")).thenReturn(true);

        mvc.perform(post(AUTH + "/verify").servletPath(AUTH + "/verify"))
                .andExpect(status().isOk()).andExpect(content().string("false"));
        mvc.perform(post(AUTH + "/verify").servletPath(AUTH + "/verify")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer target-token"))
                .andExpect(status().isOk()).andExpect(content().string("true"));

        verify(auth).verifyToken("target-token");
        verifyNoInteractions(jwt);
    }

    @Test
    void logoutWithNoSessionStillClearsCookiesAndIgnoresNonBearerHeader() throws Exception {
        mvc.perform(jsonPost("/logout", "{\"refreshToken\":\" \"}").servletPath(AUTH + "/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Basic fixture"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.message").value("Logged out successfully"))
                .andExpect(cookie().maxAge("access_token", 0));

        verify(auth).logout(argThat(request -> " ".equals(request.getRefreshToken())), isNull());
        verifyNoInteractions(jwt);
    }

    @Test
    void meUsesAuthenticatedUuidFromCookieAndRejectsAnonymousAndRevokedTokens() throws Exception {
        when(auth.getCurrentUser(ACTOR)).thenReturn(UserMeResponse.builder()
                .id(ACTOR.toString()).username("maya").role("USER").build());
        stubAccessToken("USER");

        mvc.perform(get(AUTH + "/me").cookie(new Cookie("access_token", ACCESS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(ACTOR.toString()));
        mvc.perform(get(AUTH + "/me")).andExpect(status().isForbidden());
        when(blacklist.isBlacklisted("request-jti")).thenReturn(true);
        mvc.perform(member(get(AUTH + "/me"))).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Token has been revoked"));

        verify(auth).getCurrentUser(ACTOR);
        verifyNoMoreInteractions(auth);
    }

    @Test
    void userInfoRequiresAuthorizationHeaderEvenWithAuthenticatedCookie() throws Exception {
        when(auth.getUserFromToken(ACCESS)).thenReturn(AuthResponse.UserDto.builder().username("maya").build());

        mvc.perform(member(get(AUTH + "/user"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("maya"));
        mvc.perform(get(AUTH + "/user").cookie(new Cookie("access_token", ACCESS)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_HEADER"));
        mvc.perform(get(AUTH + "/user").cookie(new Cookie("access_token", ACCESS))
                        .header(HttpHeaders.AUTHORIZATION, "Basic fixture"))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));

        verify(auth).getUserFromToken(ACCESS);
        verifyNoMoreInteractions(auth);
    }

    @Test
    void publicRecoveryAndVerificationBindBodyAndQueryToken() throws Exception {
        mvc.perform(jsonPost("/forgot-password", "{\"email\":\"maya@example.com\"}")
                        .header("X-Forwarded-For", "198.51.100.4, 192.0.2.1"))
                .andExpect(status().isAccepted()).andExpect(content().string(""));
        mvc.perform(jsonPost("/reset-password", "{\"token\":\"reset-fixture\",\"newPassword\":\"sample-password\"}"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(get(AUTH + "/verify-email").param("token", "verify-fixture"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));

        verify(resets).requestReset(argThat(request -> "maya@example.com".equals(request.getEmail())), eq("198.51.100.4"));
        verify(resets).resetPassword(argThat(request -> "reset-fixture".equals(request.getToken())
                && "sample-password".equals(request.getNewPassword())));
        verify(emails).verifyEmail("verify-fixture");
    }

    @Test
    void reportsMalformedBodyAndFieldErrorsBeforeDelegation() throws Exception {
        mvc.perform(jsonPost("/register", "{\"email\":\"invalid\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors[?(@.field == 'username')]").isNotEmpty())
                .andExpect(jsonPath("$.errors[?(@.field == 'email')]").isNotEmpty())
                .andExpect(jsonPath("$.errors[?(@.field == 'password')]").isNotEmpty());
        mvc.perform(jsonPost("/login", "{broken")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mvc.perform(jsonPost("/login/2fa", "{\"totpCode\":\"abc\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(jsonPost("/reset-password", "{\"token\":\"value\",\"newPassword\":\"short\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("newPassword"));

        verifyNoInteractions(auth, turnstile, resets);
    }

    @Test
    void missingVerificationQueryParameterCurrentlyMapsToGenericError() throws Exception {
        mvc.perform(get(AUTH + "/verify-email")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_SERVER_ERROR"));

        verifyNoInteractions(emails);
    }

    @Test
    void mapsLockedBannedAndDuplicateAccountsWithoutIssuingCookies() throws Exception {
        when(auth.login(any())).thenThrow(new AccountLockedException("Wait before retry", 30))
                .thenThrow(new AccountBannedException("Account banned"));
        when(auth.register(any())).thenThrow(new DuplicateUserException("Email exists"));

        mvc.perform(jsonPost("/login", CREDENTIALS)).andExpect(status().isLocked())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "30"))
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mvc.perform(jsonPost("/login", CREDENTIALS)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("USER_BANNED"));
        mvc.perform(jsonPost("/register", REGISTRATION)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_USER"));
    }

    @Test
    void failedBotCheckReturnsForbiddenWithoutDelegatingLogin() throws Exception {
        doThrow(new InvalidTurnstileException("Challenge rejected"))
                .when(turnstile).verify("fixture-challenge", "login", "127.0.0.1");

        mvc.perform(jsonPost("/login", CREDENTIALS)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_VERIFICATION_FAILED"));

        verifyNoInteractions(auth);
    }

    private static MockHttpServletRequestBuilder jsonPost(String path, String body) {
        return post(AUTH + path).contentType(APPLICATION_JSON).content(body);
    }

    private static void expectCookies(ResultActions response, boolean administrator) throws Exception {
        String name = administrator ? "admin_access_token" : "access_token";
        response.andExpect(jsonPath("$.accessToken").value("issued-access"))
                .andExpect(cookie().value(name, "issued-access"))
                .andExpect(cookie().path(name, "/"))
                .andExpect(cookie().httpOnly(name, true))
                .andExpect(cookie().secure(name, true))
                .andExpect(cookie().sameSite(name, administrator ? "Strict" : "Lax"))
                .andExpect(cookie().maxAge(name, administrator ? 1800 : 900))
                .andExpect(cookie().value("refresh_token", "issued-refresh"))
                .andExpect(cookie().path("refresh_token", "/api/auth"))
                .andExpect(cookie().httpOnly("refresh_token", true))
                .andExpect(cookie().maxAge("refresh_token", 2592000));
    }

    private static AuthResponse tokens() {
        return AuthResponse.builder().accessToken("issued-access").refreshToken("issued-refresh")
                .tokenType("Bearer").build();
    }
}
