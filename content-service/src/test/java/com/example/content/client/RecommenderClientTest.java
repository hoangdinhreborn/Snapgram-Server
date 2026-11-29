package com.example.content.client;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;

class RecommenderClientTest {
    private static final String BASE_URL = "http://recommender.example.test";
    private static final UUID VIEWER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @ParameterizedTest
    @EnumSource(ClientFailureResponse.class)
    void unusablePersonalFeedResponseReturnsEmptyRecommendationsForDatabaseFallback(ClientFailureResponse failure) {
        var builder = RestClient.builder().baseUrl(BASE_URL);
        var server = MockRestServiceServer.bindTo(builder).build();
        var client = new RecommenderClient(BASE_URL);
        ReflectionTestUtils.setField(client, "restClient", builder.build());

        server.expect(requestTo(BASE_URL + "/api/feed?page=2&size=5"))
                .andExpect(header("X-User-Id", VIEWER.toString()))
                .andRespond(failure.response());

        assertThat(client.getPersonalFeedRecommendations(VIEWER, 2, 5)).isEmpty();
        server.verify();
    }
}
