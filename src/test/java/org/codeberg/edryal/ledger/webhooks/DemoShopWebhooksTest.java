package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.jayway.jsonpath.JsonPath;

/**
 * Webhooks between the ledger and the demo's shop, over real HTTP: the shop checks the signature, can be offline, and
 * the demo can end the wait before the next attempt. It's in this package because it calls the dispatcher itself, the
 * scheduler is off in tests.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.payments.expiry.enabled=false")
@ActiveProfiles("demo")
@Import(TestcontainersConfiguration.class)
class DemoShopWebhooksTest {

    @LocalServerPort
    int port;

    @Autowired
    WebhookDispatcher dispatcher;

    RestTestClient client;
    String merchantId;
    String apiKey;
    String customer;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        String economy = call(HttpMethod.POST, "/demo/api/economy", null, "{}", 201);
        merchantId = JsonPath.read(economy, "$.shop.merchant_id");
        apiKey = JsonPath.read(economy, "$.shop.api_key");
        customer = JsonPath.read(economy, "$.customers[0].account_id");
    }

    // Cancels what wasn't sent, so other test classes don't send it.
    @AfterEach
    void tearDown() {
        client.delete().uri("/v1/webhook-endpoint").header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey).exchange();
    }

    @Test
    void theShopGetsAndAcceptsSignedWebhooks() {
        String payment = pay();
        call(HttpMethod.POST, "/v1/payments/" + payment + "/capture", apiKey, "{}", 200);
        awaitDeliveries(2);

        dispatcher.dispatchDue(Instant.now());

        assertThat(read("$.data[*].status", deliveries())).containsExactly("DELIVERED", "DELIVERED");
        List<Object> deliveryIds = read("$.data[*].id", deliveries());
        assertThat(read("$.received[*].event_id", shop())).containsExactlyInAnyOrderElementsOf(deliveryIds);
        assertThat(read("$.received[*].times", shop())).containsExactly(1, 1);
        assertThat((boolean) JsonPath.read(shop(), "$.online")).isTrue();
    }

    @Test
    void anOfflineShopGetsItsWebhooksOnceItIsBack() {
        setOnline(false);
        pay();
        awaitDeliveries(1);
        Instant firstAttempt = Instant.now();

        dispatcher.dispatchDue(firstAttempt);

        assertThat(first("status")).isEqualTo("PENDING");
        assertThat(first("attempts")).isEqualTo(1);
        assertThat(first("last_error")).isEqualTo("HTTP 503");
        assertThat(read("$.received[*]", shop())).isEmpty();
        // The first wait is 30 seconds, moved by up to 20%.
        Instant next = Instant.parse((String) first("next_attempt_at"));
        assertThat(Duration.between(firstAttempt, next)).isBetween(Duration.ofSeconds(23), Duration.ofSeconds(37));

        setOnline(true);
        dispatcher.dispatchDue(Instant.now());
        assertThat(first("status")).as("it's back, but the wait isn't over").isEqualTo("PENDING");

        assertThat(retryNow()).isEqualTo(1);
        dispatcher.dispatchDue(Instant.now());

        assertThat(first("status")).isEqualTo("DELIVERED");
        assertThat(first("attempts")).isEqualTo(2);
        assertThat(read("$.received[*].event_id", shop())).containsExactly(first("id"));
    }

    @Test
    void retryNowOnlyTouchesWebhooksThatWait() {
        pay();
        awaitDeliveries(1);
        assertThat(retryNow()).as("not tried yet").isZero();

        dispatcher.dispatchDue(Instant.now());
        assertThat(retryNow()).as("delivered").isZero();
        assertThat(first("attempts")).isEqualTo(1);
    }

    @Test
    void retryNowLeavesOtherMerchantsAlone() {
        setOnline(false);
        pay();
        awaitDeliveries(1);
        dispatcher.dispatchDue(Instant.now());
        String waitsUntil = (String) first("next_attempt_at");

        String body = """
                {"name": "Bakery", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
                """;
        String otherKey = JsonPath.read(call(HttpMethod.POST, "/v1/merchants", null, body, 201), "$.api_key");
        String answer = call(HttpMethod.POST, "/demo/api/webhook-deliveries/retry-now", otherKey, "{}", 200);

        assertThat((int) JsonPath.read(answer, "$.webhooks")).isZero();
        assertThat(first("next_attempt_at")).isEqualTo(waitsUntil);
        call(HttpMethod.POST, "/demo/api/webhook-deliveries/retry-now", "sk_test_unknown", "{}", 401);
    }

    @Test
    void theShopRefusesWebhooksThatAreNotFromTheLedger() {
        String fake = """
                {"id": "%s", "type": "payment.captured"}
                """.formatted(UUID.randomUUID());
        String guessed = "t=" + Instant.now().getEpochSecond() + ",v1=" + "ab".repeat(32);

        receive(merchantId, null, fake, 401);
        receive(merchantId, guessed, fake, 401);

        assertThat(read("$.received[*]", shop())).isEmpty();
    }

    // Whoever sees a webhook can send it again, but can't change it.
    @Test
    void aRecordedSignatureOnlyFitsItsOwnBody() {
        pay();
        awaitDeliveries(1);
        dispatcher.dispatchDue(Instant.now());
        String signature = (String) read("$.received[*].signature", shop()).getFirst();
        String body = body();

        receive(merchantId, signature, body.replace("2599", "9999"), 401);
        receive(merchantId, signature, body, 200);

        assertThat(read("$.received[*].event_id", shop())).as("the same one twice").containsExactly(first("id"));
        assertThat(read("$.received[*].times", shop())).containsExactly(2);
    }

    @Test
    void afterStartingOverTheOldShopIsGone() {
        String oldShop = merchantId;
        String oldKey = apiKey;
        setOnline(false);

        setUp();

        assertThat((String) JsonPath.read(shop(), "$.merchant_id")).isEqualTo(merchantId).isNotEqualTo(oldShop);
        assertThat((boolean) JsonPath.read(shop(), "$.online")).isTrue();
        receive(oldShop, null, "{}", 404);
        client.delete().uri("/v1/webhook-endpoint").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldKey).exchange();
    }

    @Test
    void theSwitchNeedsAValue() {
        call(HttpMethod.PUT, "/demo/api/shop/online", null, "{}", 400);
        assertThat((boolean) JsonPath.read(shop(), "$.online")).isTrue();
    }

    private String pay() {
        String body = """
                {"customer_account_id": "%s", "amount": {"value": 2599, "currency": "EUR"}}
                """.formatted(customer);
        return JsonPath.read(call(HttpMethod.POST, "/v1/payments", apiKey, body, 201), "$.id");
    }

    private void setOnline(boolean online) {
        call(HttpMethod.PUT, "/demo/api/shop/online", null, "{\"online\": " + online + "}", 200);
    }

    private int retryNow() {
        String answer = call(HttpMethod.POST, "/demo/api/webhook-deliveries/retry-now", apiKey, "{}", 200);
        return JsonPath.read(answer, "$.webhooks");
    }

    private void receive(String merchantId, String signature, String body, int expectedStatus) {
        var request = client.post()
                .uri("/demo/api/shops/{id}/webhooks", merchantId)
                .contentType(MediaType.APPLICATION_JSON);
        if (signature != null) {
            request = request.header(WebhookSignature.HEADER, signature);
        }
        request.body(body.getBytes(StandardCharsets.UTF_8)).exchange().expectStatus().isEqualTo(expectedStatus);
    }

    // Written after the payment's transaction, on another thread.
    private void awaitDeliveries(int count) {
        await().atMost(Duration.ofSeconds(5)).until(() -> read("$.data[*].id", deliveries()).size() == count);
    }

    private String deliveries() {
        return call(HttpMethod.GET, "/v1/webhook-deliveries", apiKey, null, 200);
    }

    private Object first(String field) {
        Map<String, Object> delivery = JsonPath.read(deliveries(), "$.data[0]");
        return delivery.get(field);
    }

    /** The body as it was sent. The API shows it as JSON, in the same order and without spaces. */
    private String body() {
        String list = deliveries();
        int start = list.indexOf("\"event\":") + "\"event\":".length();
        return list.substring(start, list.lastIndexOf("}]}"));
    }

    private String shop() {
        return call(HttpMethod.GET, "/demo/api/shop", null, null, 200);
    }

    private static List<Object> read(String path, String json) {
        return JsonPath.read(json, path);
    }

    private String call(HttpMethod method, String uri, String apiKey, String body, int expectedStatus) {
        var request = client.method(method).uri(uri).header("Idempotency-Key", UUID.randomUUID().toString());
        if (apiKey != null) {
            request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        }
        RestTestClient.RequestHeadersSpec<?> complete = body == null
                ? request
                : request.contentType(MediaType.APPLICATION_JSON).body(body);
        return complete.exchange()
                .expectStatus()
                .isEqualTo(expectedStatus)
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }
}
