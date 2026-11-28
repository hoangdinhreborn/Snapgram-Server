package com.example.auth.service.auth;

import com.example.auth.dto.auth.FacebookLoginRequest;
import com.example.auth.dto.auth.FacebookUserProfile;
import com.example.auth.dto.auth.LoginRequest;
import com.example.auth.dto.auth.RefreshTokenRequest;
import com.example.auth.entity.AuthRefreshToken;
import com.example.auth.entity.AuthUser;
import com.example.auth.entity.Role;

import java.time.Instant;
import java.util.UUID;

final class AuthTestData {
    private AuthTestData() {
    }

    static AuthUser maya(UUID id) {
        AuthUser user = new AuthUser();
        user.setId(id);
        user.setUsername("maya");
        user.setEmail("maya@example.com");
        user.setDisplayName("Maya Nguyen");
        return user;
    }

    static AuthUser passwordLoginUser() {
        AuthUser user = new AuthUser();
        user.setId(UUID.randomUUID());
        user.setUsername("testuser");
        user.setEmail("test@example.com");
        user.setPasswordHash("hashed_password");
        user.setRole(Role.USER);
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        return user;
    }

    static LoginRequest passwordLoginRequest() {
        LoginRequest request = new LoginRequest();
        request.setEmail("test@example.com");
        request.setPassword("wrong_password");
        return request;
    }

    static RefreshTokenRequest refreshRequest(String token) {
        RefreshTokenRequest request = new RefreshTokenRequest();
        request.setRefreshToken(token);
        return request;
    }

    static AuthRefreshToken storedRefreshToken(UUID userId, String jti, Instant expiresAt) {
        AuthRefreshToken token = new AuthRefreshToken();
        token.setUserId(userId);
        token.setJti(jti);
        token.setExpiresAt(expiresAt);
        return token;
    }

    static FacebookLoginRequest facebookAccessTokenRequest() {
        return FacebookLoginRequest.builder().accessToken("facebook-access").build();
    }

    static FacebookUserProfile facebookProfile() {
        return FacebookUserProfile.builder()
                .id("fb_123456789")
                .name("Nguyễn Văn A")
                .email("nguyenvana@gmail.com")
                .picture(FacebookUserProfile.PictureWrapper.builder()
                        .data(FacebookUserProfile.PictureData.builder()
                                .url("https://graph.facebook.com/picture.jpg")
                                .build())
                        .build())
                .build();
    }
}
