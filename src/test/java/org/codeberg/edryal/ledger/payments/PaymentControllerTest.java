package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

    @Autowired
    PaymentIntegrity integrity;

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

    // The merchant is resolved before the body is validated, so a caller without a key learns nothing about
    // what a valid request looks like.
    @Test
    void missingApiKeyIs401EvenWithAnInvalidBody() {
        client.post()
                .uri("/v1/payments")
                .header(Idempotency.HEADER, newKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .exchange()
                .expectStatus()
                .isUnauthorized()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/unauthenticated");
    }

    @Test
    void everyPaymentEndpointNeedsAnApiKey() {
        String id = UUID.randomUUID().toString();

        client.get().uri("/v1/payments/" + id).exchange().expectStatus().isUnauthorized();
        client.get().uri("/v1/payments/" + id + "/refunds").exchange().expectStatus().isUnauthorized();
        for (String action : List.of("capture", "void", "refunds")) {
            client.post()
                    .uri("/v1/payments/" + id + "/" + action)
                    .header(Idempotency.HEADER, newKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"amount\": {\"value\": 100, \"currency\": \"EUR\"}}")
                    .exchange()
                    .expectStatus()
                    .isUnauthorized();
        }
    }

    @Test
    void theBearerSchemeIsCaseInsensitive() {
        String apiKey = createCoffeeShop();
        AccountId catalin = walletWith(7500);
        String body = authorizeBody(catalin, 2599);

        client.post()
                .uri("/v1/payments")
                .header(HttpHeaders.AUTHORIZATION, "bearer " + apiKey)
                .header(Idempotency.HEADER, newKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .expectStatus()
                .isCreated();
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

    @Test
    void captureMovesTheHoldToTheMerchantAndTheFee() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(coffeeShop.apiKey(), catalin, 2599);
        Money holdsBefore = ledger.balanceOf(holds());
        Money feesBefore = ledger.balanceOf(fees());

        capture(coffeeShop.apiKey(), newKey(), id).expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("CAPTURED");

        assertThat(ledger.balanceOf(holds())).isEqualTo(holdsBefore.minus(eur(2599)));
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(2538));
        assertThat(ledger.balanceOf(fees())).isEqualTo(feesBefore.plus(eur(61)));
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));
    }

    @Test
    void captureWithoutAFeePaysTheMerchantEverything() {
        TestMerchant freeShop = createMerchant(0, 0);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(freeShop.apiKey(), catalin, 2599);
        Money feesBefore = ledger.balanceOf(fees());

        capture(freeShop.apiKey(), newKey(), id).expectStatus().isOk();

        assertThat(ledger.balanceOf(freeShop.balanceAccount())).isEqualTo(eur(2599));
        assertThat(ledger.balanceOf(fees())).isEqualTo(feesBefore);
    }

    @Test
    void voidGivesTheMoneyBack() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(coffeeShop.apiKey(), catalin, 2599);
        Money holdsBefore = ledger.balanceOf(holds());

        voidPayment(coffeeShop.apiKey(), newKey(), id).expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("VOIDED");

        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
        assertThat(ledger.balanceOf(holds())).isEqualTo(holdsBefore.minus(eur(2599)));
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(0));
    }

    @Test
    void cannotCaptureAVoidedPayment() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(coffeeShop.apiKey(), catalin, 2599);
        voidPayment(coffeeShop.apiKey(), newKey(), id).expectStatus().isOk();

        capture(coffeeShop.apiKey(), newKey(), id).expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/invalid-state-transition");

        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(0));
    }

    @Test
    void captureRetryWithTheSameKeyCapturesOnce() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(coffeeShop.apiKey(), catalin, 2599);
        String key = newKey();

        capture(coffeeShop.apiKey(), key, id).expectStatus().isOk();
        capture(coffeeShop.apiKey(), key, id).expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals(Idempotency.REPLAYED_HEADER, "true");

        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(2538));
    }

    @Test
    void sameKeyOnAnotherPaymentIs422() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String first = authorizedPayment(coffeeShop.apiKey(), catalin, 1000);
        String second = authorizedPayment(coffeeShop.apiKey(), catalin, 1000);
        String key = newKey();

        capture(coffeeShop.apiKey(), key, first).expectStatus().isOk();
        capture(coffeeShop.apiKey(), key, second).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/idempotency-key-reused");
    }

    @Test
    void merchantCannotCaptureAnotherMerchantsPayment() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        TestMerchant bakery = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(coffeeShop.apiKey(), catalin, 2599);

        capture(bakery.apiKey(), newKey(), id).expectStatus().isNotFound();

        assertThat(ledger.balanceOf(bakery.balanceAccount())).isEqualTo(eur(0));
        get(coffeeShop.apiKey(), id).expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("AUTHORIZED");
    }

    @Test
    void partialRefundsGoBackToTheCustomer() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = capturedPayment(coffeeShop.apiKey(), catalin, 2599);

        String json = refund(coffeeShop.apiKey(), newKey(), id, 1000).expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        refund(coffeeShop.apiKey(), newKey(), id, 500).expectStatus().isCreated();

        assertThat((String) JsonPath.read(json, "$.payment_id")).isEqualTo(id);
        assertThat((Integer) JsonPath.read(json, "$.amount.value")).isEqualTo(1000);
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901 + 1500));
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(2538 - 1500));
        get(coffeeShop.apiKey(), id).expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("PARTIALLY_REFUNDED")
                .jsonPath("$.refunded.value")
                .isEqualTo(1500);
        refunds(coffeeShop.apiKey(), id).expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.data.length()")
                .isEqualTo(2)
                .jsonPath("$.data[0].amount.value")
                .isEqualTo(1000)
                .jsonPath("$.data[1].amount.value")
                .isEqualTo(500);
    }

    @Test
    void refundAboveWhatIsLeftIs422() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = capturedPayment(coffeeShop.apiKey(), catalin, 2599);
        refund(coffeeShop.apiKey(), newKey(), id, 2000).expectStatus().isCreated();

        refund(coffeeShop.apiKey(), newKey(), id, 600).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/refund-exceeds-captured");

        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901 + 2000));
    }

    @Test
    void fullRefundNeedsTheMerchantToCoverTheFee() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = capturedPayment(coffeeShop.apiKey(), catalin, 2599);

        // The merchant only received 25.38 EUR, the fee isn't returned.
        refund(coffeeShop.apiKey(), newKey(), id, 2599).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/insufficient-funds");
        get(coffeeShop.apiKey(), id).expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("CAPTURED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));

        deposit(coffeeShop.balanceAccount(), 61);
        refund(coffeeShop.apiKey(), newKey(), id, 2599).expectStatus().isCreated();

        get(coffeeShop.apiKey(), id).expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("REFUNDED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(0));
    }

    @Test
    void refundInAnotherCurrencyIs422() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = capturedPayment(coffeeShop.apiKey(), catalin, 2599);
        String body = """
                {"amount": {"value": 1000, "currency": "USD"}}
                """;

        postTo("/v1/payments/" + id + "/refunds", coffeeShop.apiKey(), newKey(), body).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/currency-mismatch");
    }

    @Test
    void cannotRefundBeforeCapture() {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(coffeeShop.apiKey(), catalin, 2599);

        refund(coffeeShop.apiKey(), newKey(), id, 1000).expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/invalid-state-transition");
    }

    // Who loses depends on timing. If it loaded the payment before the winner committed, @Version stops it with
    // 409 concurrent-modification. If it loaded the payment after, the status check stops it with
    // 409 invalid-state-transition. Either way only one of them moves money.
    @Test
    void concurrentCaptureAndVoidOnlyOneWins() throws Exception {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = authorizedPayment(coffeeShop.apiKey(), catalin, 2599);

        List<Callable<Integer>> attempts = List.of(
                () -> status(capture(coffeeShop.apiKey(), newKey(), id)),
                () -> status(voidPayment(coffeeShop.apiKey(), newKey(), id)));
        List<Integer> statuses = runConcurrently(attempts);

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        String json = get(coffeeShop.apiKey(), id).expectBody(String.class).returnResult().getResponseBody();
        String status = JsonPath.read(json, "$.status");
        if (status.equals("CAPTURED")) {
            assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(2538));
            assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));
        } else {
            assertThat(status).isEqualTo("VOIDED");
            assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(0));
            assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
        }
        assertThat(integrity.check()).isEmpty();
    }

    // Refunds that loaded the payment before another one committed get 409 concurrent-modification. Later ones
    // see the new total and succeed. Either way the refunds add up to what the customer got back.
    @Test
    void concurrentRefundsAddUp() throws Exception {
        TestMerchant coffeeShop = createMerchant(140, 25);
        AccountId catalin = walletWith(7500);
        String id = capturedPayment(coffeeShop.apiKey(), catalin, 2599);

        List<Callable<Integer>> attempts = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            attempts.add(() -> status(refund(coffeeShop.apiKey(), newKey(), id, 100)));
        }
        List<Integer> statuses = runConcurrently(attempts);

        assertThat(statuses).containsOnly(201, 409).contains(201);
        long refunded = 100L * statuses.stream().filter(status -> status == 201).count();
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901 + refunded));
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(2538 - refunded));
        get(coffeeShop.apiKey(), id).expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.refunded.value")
                .isEqualTo(refunded);
    }

    private static List<Integer> runConcurrently(List<Callable<Integer>> attempts) throws Exception {
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(attempts.size())) {
            for (Future<Integer> future : pool.invokeAll(attempts)) {
                statuses.add(future.get());
            }
        }
        return statuses;
    }

    private static int status(RestTestClient.ResponseSpec response) {
        return response.expectBody(String.class).returnResult().getStatus().value();
    }

    private record TestMerchant(String apiKey, AccountId balanceAccount) {
    }

    private String createCoffeeShop() {
        return createMerchant(140, 25).apiKey();
    }

    private TestMerchant createMerchant(int feeBasisPoints, long feeFixed) {
        String body = """
                {"name": "Coffee Shop", "currency": "EUR", "fee_basis_points": %d, "fee_fixed": %d}
                """.formatted(feeBasisPoints, feeFixed);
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
        String apiKey = JsonPath.read(json, "$.api_key");
        String balanceAccount = JsonPath.read(json, "$.balance_account_id");
        return new TestMerchant(apiKey, new AccountId(UUID.fromString(balanceAccount)));
    }

    private AccountId walletWith(long cents) {
        AccountId wallet = ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
        deposit(wallet, cents);
        return wallet;
    }

    private void deposit(AccountId account, long cents) {
        AccountId cash = ledger.systemAccount(SystemAccount.CASH, EUR);
        var deposit = new PostEntry(
                "test-deposit:" + UUID.randomUUID(),
                "deposit",
                List.of(Posting.debit(cash, eur(cents)), Posting.credit(account, eur(cents))));
        ledger.post(deposit);
    }

    private AccountId holds() {
        return ledger.systemAccount(SystemAccount.HOLDS, EUR);
    }

    private AccountId fees() {
        return ledger.systemAccount(SystemAccount.FEES, EUR);
    }

    private String authorizedPayment(String apiKey, AccountId customer, long cents) {
        String json = authorize(apiKey, newKey(), customer, cents).expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return JsonPath.read(json, "$.id");
    }

    private String capturedPayment(String apiKey, AccountId customer, long cents) {
        String id = authorizedPayment(apiKey, customer, cents);
        capture(apiKey, newKey(), id).expectStatus().isOk();
        return id;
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
        return postTo("/v1/payments", apiKey, key, body);
    }

    private RestTestClient.ResponseSpec capture(String apiKey, String key, String id) {
        return client.post()
                .uri("/v1/payments/{id}/capture", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .header(Idempotency.HEADER, key)
                .exchange();
    }

    private RestTestClient.ResponseSpec voidPayment(String apiKey, String key, String id) {
        return client.post()
                .uri("/v1/payments/{id}/void", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .header(Idempotency.HEADER, key)
                .exchange();
    }

    private RestTestClient.ResponseSpec refund(String apiKey, String key, String id, long cents) {
        String body = """
                {"amount": {"value": %d, "currency": "EUR"}}
                """.formatted(cents);
        return postTo("/v1/payments/" + id + "/refunds", apiKey, key, body);
    }

    private RestTestClient.ResponseSpec postTo(String uri, String apiKey, String key, String body) {
        return client.post()
                .uri(uri)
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

    private RestTestClient.ResponseSpec refunds(String apiKey, String id) {
        return client.get()
                .uri("/v1/payments/{id}/refunds", id)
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
