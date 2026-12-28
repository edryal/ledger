package org.codeberg.edryal.ledger.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.jayway.jsonpath.JsonPath;

/** The demo's shop and customers, and that its page is served. */
// The demo profile turns the expiry job on. Spring keeps this context alive for later test classes, and a job running
// in the background would expire their payments before they check them, so it's turned off here.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.payments.expiry.enabled=false")
@ActiveProfiles("demo")
@Import(TestcontainersConfiguration.class)
class DemoEconomyTest {

    @LocalServerPort
    int port;

    @Autowired
    LocalApi api;

    @Autowired
    DemoShop demoShop;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    // The shop gets webhooks. This cancels the ones that weren't sent, so other test classes don't send them.
    @AfterEach
    void tearDown() {
        client.delete()
                .uri("/v1/webhook-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + JsonPath.read(current(), "$.shop.api_key"))
                .exchange();
    }

    @Test
    void startingOverCreatesAShopAndFiveCustomersWithMoney() {
        Instant before = Instant.now();
        String economy = startOver();

        assertThat(Instant.parse(JsonPath.read(economy, "$.since"))).isAfterOrEqualTo(before.minusNanos(1000))
                .isBefore(Instant.now());
        assertThat((String) JsonPath.read(economy, "$.shop.name")).isEqualTo("Coffee Shop");
        assertThat((String) JsonPath.read(economy, "$.shop.api_key")).startsWith("sk_test_");
        assertThat(balance(JsonPath.read(economy, "$.shop.balance_account_id"))).isZero();

        List<String> names = JsonPath.read(economy, "$.customers[*].name");
        assertThat(names).containsExactly("Ana", "Bogdan", "Carol", "Dan", "Elena");
        List<String> accounts = JsonPath.read(economy, "$.customers[*].account_id");
        assertThat(accounts.stream().map(this::balance)).containsExactly(12_000L, 4_500L, 20_000L, 1_500L, 8_000L);
    }

    @Test
    void theEconomyStaysTheSameUntilStartingOver() {
        String first = startOver();
        assertThat(current()).isEqualTo(first);
        assertThat(current()).isEqualTo(first);

        String second = startOver();
        assertThat(merchantId(second)).isNotEqualTo(merchantId(first));
        assertThat(current()).isEqualTo(second);
    }

    // A new component, so there is no economy yet, as right after a start.
    @Test
    void tabsOpenedAtOnceGetTheSameEconomy() throws Exception {
        var economy = new DemoEconomy(api, demoShop);
        List<Callable<DemoEconomy.Economy>> tabs = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tabs.add(economy::current);
        }

        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<DemoEconomy.Economy> seen = new ArrayList<>();
            for (Future<DemoEconomy.Economy> tab : threads.invokeAll(tabs)) {
                seen.add(tab.get());
            }
            assertThat(seen).hasSize(8).containsOnly(economy.current());
        }
    }

    @Test
    void theShopsApiKeyWorks() {
        String economy = startOver();
        String customer = JsonPath.read(economy, "$.customers[0].account_id");
        String body = """
                {"customer_account_id": "%s", "amount": {"value": 2599, "currency": "EUR"}}
                """.formatted(customer);

        client.post()
                .uri("/v1/payments")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + JsonPath.read(economy, "$.shop.api_key"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("AUTHORIZED")
                .jsonPath("$.fee.value")
                .isEqualTo(61);
        assertThat(balance(customer)).isEqualTo(12_000 - 2599);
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
        client.get()
                .uri("/demo/index.html")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .contentTypeCompatibleWith(MediaType.TEXT_HTML);
        client.get()
                .uri("/demo/style.css")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .contentTypeCompatibleWith(MediaType.valueOf("text/css"));
        // Browsers refuse to run a module that isn't served as JavaScript.
        for (String module : List.of("js/main.js", "js/book.js", "vendor/preact.js", "vendor/htm.js")) {
            client.get()
                    .uri("/demo/" + module)
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectHeader()
                    .contentTypeCompatibleWith(MediaType.valueOf("text/javascript"));
        }
    }

    private String current() {
        return client.get()
                .uri("/demo/api/economy")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    private String startOver() {
        return client.post()
                .uri("/demo/api/economy")
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    private static String merchantId(String economy) {
        return JsonPath.read(economy, "$.shop.merchant_id");
    }

    private long balance(String accountId) {
        String json = client.get()
                .uri("/v1/accounts/{id}", accountId)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return ((Number) JsonPath.read(json, "$.balance.value")).longValue();
    }
}
