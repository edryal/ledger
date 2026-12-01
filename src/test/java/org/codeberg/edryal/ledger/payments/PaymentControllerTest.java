package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Currency;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.codeberg.edryal.ledger.bookkeeping.PostEntry;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.common.idempotency.Idempotency;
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
class PaymentControllerTest {

    private static final Currency EUR = Currency.getInstance("EUR");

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
    void authorizeMovesTheAmountIntoHolds() {
        String apiKey = createCoffeeShop();
        AccountId catalin = walletWith(7500);
        Money holdsBefore = ledger.balanceOf(holds());

        String json = authorize(apiKey, newKey(), catalin, 2599).expectStatus()
                .isCreated()
                .expectHeader()
                .exists("Location")
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat((String) JsonPath.read(json, "$.status")).isEqualTo("AUTHORIZED");
        assertThat((Integer) JsonPath.read(json, "$.fee.value")).isEqualTo(61);
        assertThat((Integer) JsonPath.read(json, "$.net.value")).isEqualTo(2538);
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));
        assertThat(ledger.balanceOf(holds())).isEqualTo(holdsBefore.plus(eur(2599)));
    }

    @Test
    void insufficientFundsSavesADeclinedPaymentAndMovesNothing() {
        String apiKey = createCoffeeShop();
        AccountId catalin = walletWith(1000);

        String json = authorize(apiKey, newKey(), catalin, 2599).expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat((String) JsonPath.read(json, "$.status")).isEqualTo("DECLINED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(1000));

        String id = JsonPath.read(json, "$.id");
        get(apiKey, id).expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("DECLINED");
    }

    @Test
    void retryWithTheSameKeyAuthorizesOnce() {
        String apiKey = createCoffeeShop();
        AccountId catalin = walletWith(7500);
        String key = newKey();

        String first = authorize(apiKey, key, catalin, 2599).expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        String second = authorize(apiKey, key, catalin, 2599).expectStatus()
                .isCreated()
                .expectHeader()
                .valueEquals(Idempotency.REPLAYED_HEADER, "true")
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat((String) JsonPath.read(second, "$.id")).isEqualTo(JsonPath.read(first, "$.id"));
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));
    }

    @Test
    void twoMerchantsCanUseTheSameIdempotencyKey() {
        String coffeeShop = createCoffeeShop();
        String bakery = createCoffeeShop();
        AccountId catalin = walletWith(7500);
        String key = "order-1-" + UUID.randomUUID();

        authorize(coffeeShop, key, catalin, 1000).expectStatus().isCreated();
        authorize(bakery, key, catalin, 1000).expectStatus().isCreated();

        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(5500));
    }

    @Test
    void missingApiKeyIs401() {
        AccountId catalin = walletWith(7500);
        String body = authorizeBody(catalin, 2599);

        client.post()
                .uri("/v1/payments")
                .header(Idempotency.HEADER, newKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .expectStatus()
                .isUnauthorized()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/unauthenticated");
    }

    @Test
    void unknownApiKeyIs401() {
        AccountId catalin = walletWith(7500);

        authorize("sk_test_unknown", newKey(), catalin, 2599).expectStatus().isUnauthorized();
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
    }

    @Test
    void amountNotCoveringTheFeeIs422() {
        String apiKey = createCoffeeShop();
        AccountId catalin = walletWith(7500);

        authorize(apiKey, newKey(), catalin, 25).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/amount-below-fee");
    }

    @Test
    void paymentInAnotherCurrencyIs422() {
        String apiKey = createCoffeeShop();
        AccountId catalin = walletWith(7500);
        String body = """
                {"customer_account_id": "%s", "amount": {"value": 2599, "currency": "USD"}}
                """.formatted(catalin);

        post(apiKey, newKey(), body).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/currency-mismatch");
    }

    @Test
    void unknownCustomerAccountIs404() {
        String apiKey = createCoffeeShop();

        authorize(apiKey, newKey(), AccountId.newId(), 2599).expectStatus().isNotFound();
    }

    @Test
    void merchantCannotSeeAnotherMerchantsPayment() {
        String coffeeShop = createCoffeeShop();
        String bakery = createCoffeeShop();
        AccountId catalin = walletWith(7500);
        String json = authorize(coffeeShop, newKey(), catalin, 2599).expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        String id = JsonPath.read(json, "$.id");

        get(coffeeShop, id).expectStatus().isOk();
        get(bakery, id).expectStatus().isNotFound();
    }

    private String createCoffeeShop() {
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

    private AccountId walletWith(long cents) {
        AccountId wallet = ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
        AccountId cash = ledger.systemAccount(SystemAccount.CASH, EUR);
        var deposit = new PostEntry(
                "test-deposit:" + UUID.randomUUID(),
                "deposit",
                List.of(Posting.debit(cash, eur(cents)), Posting.credit(wallet, eur(cents))));
        ledger.post(deposit);
        return wallet;
    }

    private AccountId holds() {
        return ledger.systemAccount(SystemAccount.HOLDS, EUR);
    }

    private RestTestClient.ResponseSpec authorize(String apiKey, String key, AccountId customer, long cents) {
        return post(apiKey, key, authorizeBody(customer, cents));
    }

    private static String authorizeBody(AccountId customer, long cents) {
        return """
                {"customer_account_id": "%s", "amount": {"value": %d, "currency": "EUR"}, "description": "coffee"}
                """.formatted(customer, cents);
    }

    private RestTestClient.ResponseSpec post(String apiKey, String key, String body) {
        return client.post()
                .uri("/v1/payments")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .header(Idempotency.HEADER, key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange();
    }

    private RestTestClient.ResponseSpec get(String apiKey, String id) {
        return client.get()
                .uri("/v1/payments/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .exchange();
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    private static Money eur(long cents) {
        return Money.of(cents, EUR);
    }
}
