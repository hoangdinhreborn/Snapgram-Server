package com.example.auth.dto.mapper;

import com.example.auth.dto.auth.FacebookTokenResponse;
import com.example.auth.dto.auth.FacebookUserProfile;
import com.example.auth.dto.auth.LoginRequest;
import com.example.auth.dto.auth.RegisterRequest;
import com.example.auth.dto.auth.TurnstileVerifyResponse;
import com.example.auth.dto.common.ErrorResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;

import static com.example.auth.dto.mapper.MappingFixtures.JSON;
import static com.example.auth.dto.mapper.MappingFixtures.keys;
import static org.assertj.core.api.Assertions.assertThat;

class DtoWireMappingTest {
    @ParameterizedTest
    @ValueSource(strings = {"cf-turnstile-response", "turnstileToken"})
    void mapsBothChallengeInputNamesToCanonicalOutput(String field) throws Exception {
        String input = "{\"" + field + "\":\"fixture-challenge\"}";
        var register = JSON.readValue(input, RegisterRequest.class);
        var login = JSON.readValue(input, LoginRequest.class);

        assertThat(register.getTurnstileToken()).isEqualTo("fixture-challenge");
        assertThat(login.getTurnstileToken()).isEqualTo("fixture-challenge");
        assertThat(keys(JSON.valueToTree(register))).contains("cf-turnstile-response").doesNotContain("turnstileToken");
        assertThat(keys(JSON.valueToTree(login))).contains("cf-turnstile-response").doesNotContain("turnstileToken");
    }

    @Test
    void mapsProviderTokenAndTurnstileMetadataWireNames() throws Exception {
        var token = JSON.readValue("""
                {"access_token":"fixture-token","token_type":"Bearer","expires_in":120,"unknown":"ignored"}
                """, FacebookTokenResponse.class);
        assertThat(token.getAccessToken()).isEqualTo("fixture-token");
        assertThat(token.getTokenType()).isEqualTo("Bearer");
        assertThat(token.getExpiresIn()).isEqualTo(120L);

        var challenge = JSON.readValue("""
                {"success":false,"challenge_ts":"2026-01-01T00:00:00Z","error-codes":["timeout-or-duplicate"],
                 "metadata":{"result_with_testing_key":false,"another_field":"ignored"}}
                """, TurnstileVerifyResponse.class);
        assertThat(challenge.getSuccess()).isFalse();
        assertThat(challenge.getChallengeTs()).isEqualTo("2026-01-01T00:00:00Z");
        assertThat(challenge.getErrorCodes()).containsExactly("timeout-or-duplicate");
        assertThat(challenge.getMetadata().getResultWithTestingKey()).isFalse();
    }

    @Test
    void extractsAvatarUrlFromNestedFacebookProfile() throws Exception {
        var profile = JSON.readValue("""
                {"id":"fixture","picture":{"data":{"url":"https://example.test/avatar.png","is_silhouette":true,
                "height":64,"width":64,"extra":0}},"unknown":true}
                """, FacebookUserProfile.class);

        assertThat(profile.getAvatarUrl()).isEqualTo("https://example.test/avatar.png");
        assertThat(profile.getPicture().getData().getIsSilhouette()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"picture\":{}}", "{\"picture\":{\"data\":{\"width\":64}}}"})
    void omitsAvatarWhenNestedProfileDoesNotSupplyIt(String json) throws Exception {
        assertThat(JSON.readValue(json, FacebookUserProfile.class).getAvatarUrl()).isNull();
    }

    @Test
    void stampsErrorFactoryResultsAndOmitsOptionalCodeAndErrors() {
        var before = Instant.now();
        var generic = ErrorResponse.of(400, "Bad Request", "Invalid input");
        var coded = ErrorResponse.of(409, "DUPLICATE", "Conflict", "Already exists");
        var after = Instant.now();

        assertThat(generic.getTimestamp()).isBetween(before, after);
        assertThat(coded.getTimestamp()).isBetween(before, after);
        var json = JSON.valueToTree(generic);
        assertThat(keys(json)).containsExactlyInAnyOrder("status", "error", "message", "timestamp");
        assertThat(json.path("status").asInt()).isEqualTo(400);
        assertThat(json.path("message").asText()).isEqualTo("Invalid input");
        assertThat(JSON.valueToTree(coded).path("code").asText()).isEqualTo("DUPLICATE");
    }
}
