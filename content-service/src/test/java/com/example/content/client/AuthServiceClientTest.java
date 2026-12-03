package com.example.content.client;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;

class AuthServiceClientTest {
    private static final String BASE_URL = "http://auth.example.test";
    private static final UUID VIEWER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID AUTHOR = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @ParameterizedTest
    @EnumSource(ClientFailureResponse.class)
    void unavailableBlockInformationFallsBackToNoBlocking(ClientFailureResponse failure) {
        var builder = RestClient.builder().baseUrl(BASE_URL);
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new AuthServiceClient(BASE_URL);
        ReflectionTestUtils.setField(client, "restClient", builder.build());

        server.expect(requestTo(BASE_URL + "/api/users/internal/is-blocked?userA=" + VIEWER + "&userB=" + AUTHOR))
                .andRespond(failure.response());
        server.expect(requestTo(BASE_URL + "/api/users/internal/mutual-blocks/" + VIEWER))
                .andRespond(failure.response());

        assertThat(client.isMutuallyBlocked(VIEWER, AUTHOR)).isFalse();
        assertThat(client.getMutualBlockedUserIds(VIEWER)).isEmpty();
        server.verify();
    }
}
