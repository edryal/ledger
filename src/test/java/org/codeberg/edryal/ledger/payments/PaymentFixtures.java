package org.codeberg.edryal.ledger.payments;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.codeberg.edryal.ledger.bookkeeping.PostEntry;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.common.idempotency.Idempotency;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.jayway.jsonpath.JsonPath;

/** Sets up merchants, wallets and payments for payment tests, through the API like a real client. */
class PaymentFixtures {

    static final Currency EUR = Currency.getInstance("EUR");

    private final RestTestClient client;
    private final Ledger ledger;
    private final JdbcClient jdbc;

    PaymentFixtures(RestTestClient client, Ledger ledger, JdbcClient jdbc) {
        this.client = client;
        this.ledger = ledger;
        this.jdbc = jdbc;
    }

    record TestMerchant(MerchantId id, String apiKey, AccountId balanceAccount) {
    }

    /** A EUR merchant charging 1.4% + 0.25 EUR. */
    TestMerchant coffeeShop() {
        return merchant(140, 25);
    }

    TestMerchant merchant(int feeBasisPoints, long feeFixed) {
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
        String id = JsonPath.read(json, "$.id");
        String apiKey = JsonPath.read(json, "$.api_key");
        String balanceAccount = JsonPath.read(json, "$.balance_account_id");
        return new TestMerchant(
                new MerchantId(UUID.fromString(id)),
                apiKey,
                new AccountId(UUID.fromString(balanceAccount)));
    }

    AccountId walletWith(long cents) {
        AccountId wallet = ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
        deposit(wallet, cents);
        return wallet;
    }

    void deposit(AccountId account, long cents) {
        AccountId cash = ledger.systemAccount(SystemAccount.CASH, EUR);
        var deposit = new PostEntry(
                "test-deposit:" + UUID.randomUUID(),
                "deposit",
                List.of(Posting.debit(cash, eur(cents)), Posting.credit(account, eur(cents))));
        ledger.post(deposit);
    }

    /** Authorizes a payment and returns the response body. */
    String authorizeJson(TestMerchant merchant, AccountId customer, long cents) {
        return authorize(merchant.apiKey(), newKey(), customer, cents).expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    PaymentId authorized(TestMerchant merchant, AccountId customer, long cents) {
        String id = JsonPath.read(authorizeJson(merchant, customer, cents), "$.id");
        return new PaymentId(UUID.fromString(id));
    }

    PaymentId captured(TestMerchant merchant, AccountId customer, long cents) {
        PaymentId id = authorized(merchant, customer, cents);
        capture(merchant.apiKey(), newKey(), id).expectStatus().isOk();
        return id;
    }

    /** Moves the payment's expiry into the past, as if its 7 days were over. Only this payment becomes due. */
    void makeDue(PaymentId id) {
        expireAt(id, Instant.now().minusSeconds(60));
    }

    void expireAt(PaymentId id, Instant expiresAt) {
        String sql = "UPDATE payments SET expires_at = :expiresAt WHERE id = :id";
        jdbc.sql(sql).param("expiresAt", expiresAt.atOffset(ZoneOffset.UTC)).param("id", id.value()).update();
    }

    RestTestClient.ResponseSpec authorize(String apiKey, String key, AccountId customer, long cents) {
        String body = """
                {"customer_account_id": "%s", "amount": {"value": %d, "currency": "EUR"}, "description": "coffee"}
                """.formatted(customer, cents);
        return post("/v1/payments", apiKey, key, body);
    }

    RestTestClient.ResponseSpec capture(String apiKey, String key, PaymentId id) {
        return post("/v1/payments/" + id + "/capture", apiKey, key, null);
    }

    RestTestClient.ResponseSpec voidPayment(String apiKey, String key, PaymentId id) {
        return post("/v1/payments/" + id + "/void", apiKey, key, null);
    }

    RestTestClient.ResponseSpec refund(String apiKey, String key, PaymentId id, long cents) {
        String body = """
                {"amount": {"value": %d, "currency": "EUR"}}
                """.formatted(cents);
        return post("/v1/payments/" + id + "/refunds", apiKey, key, body);
    }

    RestTestClient.ResponseSpec get(String apiKey, PaymentId id) {
        return client.get()
                .uri("/v1/payments/{id}", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .exchange();
    }

    String status(TestMerchant merchant, PaymentId id) {
        String json = get(merchant.apiKey(), id).expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return JsonPath.read(json, "$.status");
    }

    /** A POST with any body, for requests the other helpers can't build, such as invalid ones. */
    RestTestClient.ResponseSpec post(String uri, String apiKey, String key, String body) {
        var request = client.post()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .header(Idempotency.HEADER, key);
        if (body == null) {
            return request.exchange();
        }
        return request.contentType(MediaType.APPLICATION_JSON).body(body).exchange();
    }

    AccountId holds() {
        return ledger.systemAccount(SystemAccount.HOLDS, EUR);
    }

    AccountId fees() {
        return ledger.systemAccount(SystemAccount.FEES, EUR);
    }

    static String newKey() {
        return UUID.randomUUID().toString();
    }

    static Money eur(long cents) {
        return Money.of(cents, EUR);
    }
}
