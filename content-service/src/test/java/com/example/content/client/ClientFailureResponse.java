package com.example.content.client;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ResponseCreator;

import java.net.ConnectException;
import java.net.SocketTimeoutException;

import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

enum ClientFailureResponse {
    TIMEOUT, CONNECTION_REFUSED, UNAVAILABLE, MALFORMED_JSON, EMPTY_BODY;

    ResponseCreator response() {
        return switch (this) {
            case TIMEOUT -> withException(new SocketTimeoutException("Simulated read timeout"));
            case CONNECTION_REFUSED -> withException(new ConnectException("Simulated connection refusal"));
            case UNAVAILABLE -> withStatus(HttpStatus.SERVICE_UNAVAILABLE);
            case MALFORMED_JSON -> withSuccess("{\"broken\":", MediaType.APPLICATION_JSON);
            case EMPTY_BODY -> withNoContent();
        };
    }
}
