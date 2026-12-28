package org.codeberg.edryal.ledger.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.jayway.jsonpath.JsonPath;

/** The dashboard page and the payment bursts behind its double-spend and retry-storm scenes. */
// The demo profile turns the expiry job on. Spring keeps this context alive for later test classes, and a job running
// in the background would expire their payments before they check them, so it's turned off here.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.payments.expiry.enabled=false")
@ActiveProfiles("demo")
@Import(TestcontainersConfiguration.class)
class DemoDashboardTest {

    @LocalServerPort
    int port;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void thePageAndItsFilesAreServed() {
        client.get()
                .uri("/demo")
                .exchange()
                .expectStatus()
                .is3xxRedirection()
                .expectHeader()
                .valueEquals("Location", "/demo/index.html");
        String page = client.get()
                .uri("/demo/index.html")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .contentTypeCompatibleWith(MediaType.TEXT_HTML)
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        assertThat(page).contains("<title>ledger demo</title>").contains("demo.js").contains("demo.css");
        client.get().uri("/demo/demo.js").exchange().expectStatus().isOk();
        client.get().uri("/demo/demo.css").exchange().expectStatus().isOk();
    }

    @Test
    void theRedirectKeepsTheQuery() {
        client.get()
                .uri("/demo?autoplay&speed=2")
                .exchange()
                .expectStatus()
                .is3xxRedirection()
                .expectHeader()
                .valueEquals("Location", "/demo/index.html?autoplay&speed=2");
    }

    // 50 payments of 10.00 against 100.00, all at once. Row locks make them run one after another on the wallet, so
    // exactly 10 fit and the wallet ends at exactly zero.
    @Test
    void aDoubleSpendBurstAuthorizesOnlyWhatTheWalletHolds() {
        String apiKey = createMerchant();
        String wallet = walletWith(10000);

        String json = burst(apiKey, wallet, 1000, 50, false);

        List<Map<String, Object>> results = JsonPath.read(json, "$.results");
        assertThat(results).hasSize(50);
        assertThat(results).extracting(result -> result.get("http_status")).containsOnly(201);
        assertThat(results).extracting(result -> result.get("replayed")).containsOnly(false);
        assertThat(results).extracting(result -> result.get("payment_id")).doesNotHaveDuplicates();
        assertThat(results).filteredOn(result -> "AUTHORIZED".equals(result.get("payment_status"))).hasSize(10);
        assertThat(results).filteredOn(result -> "DECLINED".equals(result.get("payment_status"))).hasSize(40);
        assertThat(balance(wallet)).isZero();
    }

    // Requests that ran one after another would take as long as all of them together.
    @Test
    void burstRequestsRunAtTheSameTime() {
        String apiKey = createMerchant();
        String wallet = walletWith(100000);

        String json = burst(apiKey, wallet, 100, 50, false);

        List<Integer> started = JsonPath.read(json, "$.results[*].started_micros");
        List<Integer> finished = JsonPath.read(json, "$.results[*].finished_micros");
        long sumOfDurations = 0;
        for (int i = 0; i < started.size(); i++) {
            sumOfDurations += finished.get(i) - started.get(i);
        }
        int elapsed = JsonPath.read(json, "$.elapsed_millis");
        assertThat(sumOfDurations / 1000).isGreaterThan(elapsed);
        // No request can start before the burst, or be answered after it ended.
        assertThat(started).allSatisfy(micros -> assertThat(micros).isNotNegative());
        assertThat(finished).allSatisfy(micros -> assertThat(micros / 1000).isLessThanOrEqualTo(elapsed));
    }

    @Test
    void aRetryStormCreatesOnePaymentAndReplaysTheRest() {
        String apiKey = createMerchant();
        String wallet = walletWith(10000);

        String json = burst(apiKey, wallet, 2599, 20, true);

        List<Map<String, Object>> results = JsonPath.read(json, "$.results");
        assertThat(results).hasSize(20);
        assertThat(results).extracting(result -> result.get("http_status")).containsOnly(201);
        assertThat(results).extracting(result -> result.get("payment_status")).containsOnly("AUTHORIZED");
        assertThat(results).extracting(result -> result.get("payment_id"))
                .containsOnly(results.getFirst().get("payment_id"));
        assertThat(results).filteredOn(result -> Boolean.FALSE.equals(result.get("replayed"))).hasSize(1);
        assertThat(results).filteredOn(result -> Boolean.TRUE.equals(result.get("replayed"))).hasSize(19);
        assertThat(balance(wallet)).isEqualTo(10000 - 2599);
    }

    @Test
    void burstPaymentsHaveTheGivenDescription() {
        String apiKey = createMerchant();
        String wallet = walletWith(10000);
        String body = """
                {"api_key": "%s", "customer_account_id": "%s", "amount": {"value": 280, "currency": "EUR"},
                 "description": "Espresso", "count": 2, "same_idempotency_key": false}
                """.formatted(apiKey, wallet);
        String withDescription = postBurst(body).expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        String without = burst(apiKey, wallet, 280, 1, false);

        List<String> described = JsonPath.read(withDescription, "$.results[*].payment_id");
        assertThat(described).hasSize(2).allSatisfy(id -> assertThat(description(apiKey, id)).isEqualTo("Espresso"));
        String id = JsonPath.read(without, "$.results[0].payment_id");
        assertThat(description(apiKey, id)).isEqualTo("burst");
    }

    private String description(String apiKey, String paymentId) {
        String json = client.get()
                .uri("/v1/payments/{id}", paymentId)
                .header("Authorization", "Bearer " + apiKey)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return JsonPath.read(json, "$.description");
    }

    @Test
    void aBurstWithAnUnknownApiKeyGets401s() {
        String wallet = walletWith(10000);

        String json = burst("sk_test_unknown", wallet, 1000, 3, false);

        List<Map<String, Object>> results = JsonPath.read(json, "$.results");
        assertThat(results).extracting(result -> result.get("http_status")).containsOnly(401);
        assertThat(results).extracting(result -> result.get("payment_id")).containsOnly((Object) null);
        assertThat(balance(wallet)).isEqualTo(10000);
    }

    @Test
    void invalidBurstsAre400() {
        String wallet = walletWith(100);

        postBurst(burstBody("sk_test_x", wallet, 100, 0, false)).expectStatus().isBadRequest();
        postBurst(burstBody("sk_test_x", wallet, 100, 201, false)).expectStatus().isBadRequest();
        postBurst(burstBody("", wallet, 100, 1, false)).expectStatus().isBadRequest();
        postBurst(burstBody("sk_test_x", wallet, -1, 1, false)).expectStatus().isBadRequest();
    }

    private String burst(String apiKey, String wallet, long cents, int count, boolean sameKey) {
        return postBurst(burstBody(apiKey, wallet, cents, count, sameKey)).expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    private static String burstBody(String apiKey, String wallet, long cents, int count, boolean sameKey) {
        return """
                {"api_key": "%s", "customer_account_id": "%s", "amount": {"value": %d, "currency": "EUR"},
                 "count": %d, "same_idempotency_key": %b}
                """.formatted(apiKey, wallet, cents, count, sameKey);
    }

    private RestTestClient.ResponseSpec postBurst(String body) {
        return client.post()
                .uri("/demo/api/payment-bursts")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange();
    }

    private String createMerchant() {
        String body = """
                {"name": "Bakery", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
                """;
        String json = post("/v1/merchants", null, body);
        return JsonPath.read(json, "$.api_key");
    }

    private String walletWith(long cents) {
        String accountBody = """
                {"type": "CUSTOMER_WALLET", "currency": "EUR", "owner_id": "%s"}
                """.formatted(UUID.randomUUID());
        String wallet = JsonPath.read(post("/v1/accounts", null, accountBody), "$.id");
        if (cents > 0) {
            String depositBody = """
                    {"account_id": "%s", "amount": {"value": %d, "currency": "EUR"}}
                    """.formatted(wallet, cents);
            post("/v1/deposits", UUID.randomUUID().toString(), depositBody);
        }
        return wallet;
    }

    private long balance(String wallet) {
        String json = client.get()
                .uri("/v1/accounts/{id}", wallet)
                .exchange()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return ((Number) JsonPath.read(json, "$.balance.value")).longValue();
    }

    private String post(String uri, String idempotencyKey, String body) {
        var request = client.post().uri(uri).contentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }
        return request.body(body)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }
}
