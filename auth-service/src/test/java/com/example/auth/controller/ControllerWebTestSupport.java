package com.example.auth.controller;

import com.example.auth.config.RateLimitInterceptor;
import com.example.auth.config.SecurityConfig;
import com.example.auth.security.CookieUtils;
import com.example.auth.security.JwtAuthenticationFilter;
import com.example.auth.security.JwtService;
import com.example.auth.service.TokenBlacklistService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@Import({SecurityConfig.class, JwtAuthenticationFilter.class, CookieUtils.class})
@ImportAutoConfiguration({ServletWebSecurityAutoConfiguration.class, SecurityFilterAutoConfiguration.class})
@TestPropertySource(properties = {
        "app.cookie.secure=true",
        "app.jwt.access-token-ttl=15m",
        "app.jwt.admin-access-token-ttl=30m",
        "app.jwt.refresh-token-ttl=30d"
})
abstract class ControllerWebTestSupport {
    static final UUID ACTOR = UUID.fromString("f2b13594-bb39-4a92-bbe2-d45c815100b5");
    static final UUID TARGET = UUID.fromString("cf171554-1bf2-46f5-83f4-7a9be6c97f64");
    static final String ACCESS = "request-access-token";
    static final String AUTH = "/api/auth";
    static final String ADMIN = AUTH + "/admin";
    static final String USERS = "/api/users";

    @Autowired MockMvc mvc;
    @MockitoBean JwtService jwt;
    @MockitoBean TokenBlacklistService blacklist;
    @MockitoBean RateLimitInterceptor rateLimit;

    @BeforeEach
    void allowRequestsThroughTheRateLimiter() throws Exception {
        when(rateLimit.preHandle(any(), any(), any())).thenReturn(true);
    }

    MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder request, String role,
                                                String... permissions) {
        stubAccessToken(role, permissions);
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + ACCESS);
    }

    void stubAccessToken(String role, String... permissions) {
        when(jwt.isAccessToken(ACCESS)).thenReturn(true);
        when(jwt.getUserId(ACCESS)).thenReturn(ACTOR);
        when(jwt.getJti(ACCESS)).thenReturn("request-jti");
        when(jwt.getRoles(ACCESS)).thenReturn(List.of(role));
        when(jwt.getPermissions(ACCESS)).thenReturn(List.of(permissions));
    }

    MockHttpServletRequestBuilder member(MockHttpServletRequestBuilder request) {
        return authenticated(request, "USER");
    }

    MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder request) {
        return authenticated(request, "ADMIN");
    }
}
