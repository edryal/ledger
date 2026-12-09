package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WebhookEndpointControllerTest {

    @Autowired
    WebApplicationContext context;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
    }

    @Test
    void putCreatesTheEndpointWithANewSecret() {
        String apiKey = createMerchant();
        Instant before = Instant.now();

        String json = put(apiKey, "http://localhost:9999/hooks").expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat((String) JsonPath.read(json, "$.url")).isEqualTo("http://localhost:9999/hooks");
        // "whsec_" and 32 random bytes in base64url without padding: 43 characters.
        assertThat((String) JsonPath.read(json, "$.secret")).matches("whsec_[A-Za-z0-9_-]{43}");
        Instant createdAt = Instant.parse(JsonPath.read(json, "$.created_at"));
        assertThat(createdAt).isBetween(before.minusSeconds(1), Instant.now());
        assertThat((String) JsonPath.read(json, "$.updated_at")).isEqualTo(JsonPath.read(json, "$.created_at"));
    }

    @Test
    void getReturnsTheEndpoint() {
        String apiKey = createMerchant();
        String created = body(put(apiKey, "http://localhost:9999/hooks"));

        String json = body(get(apiKey).expectStatus().isOk());

        assertThat(json).isEqualTo(created);
    }

    @Test
    void changingTheUrlKeepsTheSecret() {
        String apiKey = createMerchant();
        String first = body(put(apiKey, "http://localhost:9999/hooks"));

        String second = body(put(apiKey, "http://localhost:8888/new"));

        assertThat((String) JsonPath.read(second, "$.url")).isEqualTo("http://localhost:8888/new");
        assertThat((String) JsonPath.read(second, "$.secret")).isEqualTo(JsonPath.read(first, "$.secret"));
        assertThat((String) JsonPath.read(second, "$.created_at")).isEqualTo(JsonPath.read(first, "$.created_at"));
        Instant firstUpdate = Instant.parse(JsonPath.read(first, "$.updated_at"));
        Instant secondUpdate = Instant.parse(JsonPath.read(second, "$.updated_at"));
        assertThat(secondUpdate).isAfter(firstUpdate);
    }

    @Test
    void eachMerchantHasItsOwnEndpointAndSecret() {
        String coffeeShop = createMerchant();
        String bakery = createMerchant();
        String coffeeShopEndpoint = body(put(coffeeShop, "http://localhost:9999/coffee"));

        get(bakery).expectStatus().isNotFound();
        String bakeryEndpoint = body(put(bakery, "http://localhost:9999/bread"));

        assertThat((String) JsonPath.read(bakeryEndpoint, "$.secret"))
                .isNotEqualTo(JsonPath.read(coffeeShopEndpoint, "$.secret"));
        assertThat((String) JsonPath.read(body(get(coffeeShop)), "$.url")).isEqualTo("http://localhost:9999/coffee");
    }

    @Test
    void deleteRemovesTheEndpoint() {
        String apiKey = createMerchant();
        put(apiKey, "http://localhost:9999/hooks").expectStatus().isOk();

        delete(apiKey).expectStatus().isNoContent();

        get(apiKey).expectStatus()
                .isNotFound()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/not-found")
                .jsonPath("$.detail")
                .isEqualTo("no webhook endpoint is set, create one with PUT /v1/webhook-endpoint");
        delete(apiKey).expectStatus().isNotFound();
    }

    @Test
    void anEndpointCreatedAgainGetsANewSecret() {
        String apiKey = createMerchant();
        String first = body(put(apiKey, "http://localhost:9999/hooks"));
        delete(apiKey).expectStatus().isNoContent();

        String second = body(put(apiKey, "http://localhost:9999/hooks"));

        assertThat((String) JsonPath.read(second, "$.secret")).isNotEqualTo(JsonPath.read(first, "$.secret"));
    }

    @Test
    void aUrlThatIsNotAllowedIs422() {
        String apiKey = createMerchant();

        put(apiKey, "ftp://localhost/hooks").expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/invalid-webhook-url")
                .jsonPath("$.detail")
                .isEqualTo("the URL must start with https://");
        get(apiKey).expectStatus().isNotFound();
    }

    @Test
    void aMissingOrTooLongUrlIs400() {
        String apiKey = createMerchant();

        put(apiKey, "").expectStatus().isBadRequest();
        put(apiKey, "http://localhost/" + "a".repeat(2048)).expectStatus().isBadRequest();
    }

    @Test
    void everyEndpointNeedsAnApiKey() {
        put("sk_test_unknown", "http://localhost:9999/hooks").expectStatus()
                .isUnauthorized()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/unauthenticated");
        get("sk_test_unknown").expectStatus().isUnauthorized();
        delete("sk_test_unknown").expectStatus().isUnauthorized();
    }

    private RestTestClient.ResponseSpec put(String apiKey, String url) {
        String body = """
                {"url": "%s"}
                """.formatted(url);
        return client.put()
                .uri("/v1/webhook-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange();
    }

    private RestTestClient.ResponseSpec get(String apiKey) {
        return client.get()
                .uri("/v1/webhook-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .exchange();
    }

    private RestTestClient.ResponseSpec delete(String apiKey) {
        return client.delete()
                .uri("/v1/webhook-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .exchange();
    }

    private static String body(RestTestClient.ResponseSpec response) {
        return response.expectBody(String.class).returnResult().getResponseBody();
    }

    private String createMerchant() {
        String body = """
                {"name": "Coffee Shop", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
                """;
        String json = client.post()
                .uri("/v1/merchants")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return JsonPath.read(json, "$.api_key");
    }
}
