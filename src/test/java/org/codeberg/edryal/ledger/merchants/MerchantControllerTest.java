package org.codeberg.edryal.ledger.merchants;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.common.Money;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class MerchantControllerTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    Ledger ledger;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
    }

    @Test
    void createsMerchantWithBalanceAccountAndApiKey() {
        String body = """
                {"name": "Coffee Shop", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
                """;
        String json = create(body).expectStatus()
                .isCreated()
                .expectHeader()
                .exists("Location")
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat((String) JsonPath.read(json, "$.name")).isEqualTo("Coffee Shop");
        assertThat((Integer) JsonPath.read(json, "$.fee_basis_points")).isEqualTo(140);
        assertThat((String) JsonPath.read(json, "$.api_key")).startsWith("sk_test_");

        var balanceAccount = AccountId.parse(JsonPath.read(json, "$.balance_account_id"));
        assertThat(ledger.balanceOf(balanceAccount)).isEqualTo(Money.of(0, "EUR"));
    }

    @Test
    void apiKeyIsShownOnlyOnCreation() {
        String body = """
                {"name": "Bakery", "currency": "EUR", "fee_basis_points": 100, "fee_fixed": 0}
                """;
        String json = create(body).expectStatus().isCreated().expectBody(String.class).returnResult().getResponseBody();
        String id = JsonPath.read(json, "$.id");

        client.get()
                .uri("/v1/merchants/{id}", id)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.name")
                .isEqualTo("Bakery")
                .jsonPath("$.api_key")
                .doesNotExist();
    }

    @Test
    void feeAboveHundredPercentIs400() {
        String body = """
                {"name": "Greedy", "currency": "EUR", "fee_basis_points": 10001, "fee_fixed": 0}
                """;
        create(body).expectStatus().isBadRequest().expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    void blankNameIs400() {
        String body = """
                {"name": " ", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
                """;
        create(body).expectStatus().isBadRequest();
    }

    @Test
    void unsupportedCurrencyIs422() {
        String body = """
                {"name": "Swiss Shop", "currency": "CHF", "fee_basis_points": 140, "fee_fixed": 25}
                """;
        create(body).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/unsupported-currency");
    }

    @Test
    void unknownMerchantIs404() {
        client.get()
                .uri("/v1/merchants/{id}", UUID.randomUUID())
                .exchange()
                .expectStatus()
                .isNotFound()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/not-found");
    }

    private RestTestClient.ResponseSpec create(String json) {
        return client.post().uri("/v1/merchants").contentType(MediaType.APPLICATION_JSON).body(json).exchange();
    }
}
