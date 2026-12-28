package org.codeberg.edryal.ledger.demo;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls this app's own public API over HTTP, like any other client. */
@Component
@Profile("demo")
class LocalApi {

    private final Environment environment;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    LocalApi(Environment environment, JsonMapper json) {
        this.environment = environment;
        this.json = json;
    }

    /**
     * The port is only known once the server has started, and it's random in tests.
     *
     * @throws IllegalStateException if no web server is running
     */
    String baseUrl() {
        Integer port = environment.getProperty("local.server.port", Integer.class);
        if (port == null) {
            throw new IllegalStateException("no web server is running, so there is nothing to send requests to");
        }
        return "http://localhost:" + port;
    }

    /**
     * POSTs {@code body} as JSON with a new idempotency key.
     *
     * @return the response body
     * @throws IllegalStateException if the answer isn't {@code 201 Created}
     */
    JsonNode create(String path, Object body) {
        HttpRequest request = jsonRequest(path).header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(jsonBody(body))
                .build();
        return send(request, 201);
    }

    /**
     * PUTs {@code body} as JSON, as the merchant with this API key.
     *
     * @return the response body
     * @throws IllegalStateException if the answer isn't {@code 200 OK}
     */
    JsonNode put(String path, String apiKey, Object body) {
        HttpRequest request = jsonRequest(path).header("Authorization", "Bearer " + apiKey).PUT(jsonBody(body)).build();
        return send(request, 200);
    }

    private HttpRequest.Builder jsonRequest(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl() + path)).header("Content-Type", "application/json");
    }

    private HttpRequest.BodyPublisher jsonBody(Object body) {
        return HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
    }

    private JsonNode send(HttpRequest request, int expectedStatus) {
        String call = request.method() + " " + request.uri().getPath();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != expectedStatus) {
                String problem = "%s answered %d: %s".formatted(call, response.statusCode(), response.body());
                throw new IllegalStateException(problem);
            }
            return json.readTree(response.body());
        } catch (IOException e) {
            throw new IllegalStateException(call + " failed", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(call + " was interrupted", e);
        }
    }
}
