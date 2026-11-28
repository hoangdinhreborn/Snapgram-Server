package com.example.auth.dto.mapper;

import com.example.auth.entity.AuthUser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

final class MappingFixtures {
    static final UUID ID = UUID.fromString("d97abe49-12c3-47b1-862c-fa48265b88b3");
    static final Instant CREATED = Instant.parse("2024-05-18T10:15:30Z");
    static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private MappingFixtures() {
    }

    static AuthUser user() {
        var user = new AuthUser();
        user.setId(ID);
        user.setUsername("maya");
        user.setDisplayName("Maya Nguyen");
        user.setEmail("maya@example.test");
        user.setAvatarUrl("https://example.test/avatar.png");
        user.setPasswordHash("fixture-password-hash");
        user.setTotpSecret("fixture-totp-secret");
        user.setBackupCodesHash("fixture-backup-hash");
        user.setFailedLoginAttempts(2);
        user.setLockedUntil(CREATED);
        user.setEmailVerified(true);
        user.setTwoFaEnabled(true);
        user.setCreatedAt(CREATED);
        return user;
    }

    static Set<String> keys(JsonNode json) {
        var names = new HashSet<String>();
        json.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
