package org.codeberg.edryal.ledger.transfers;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.common.idempotency.Idempotency;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

/**
 * Deposits, withdrawals and transfers only move customer and merchant money. A request naming a platform system
 * account is refused before anything is posted, otherwise it could drain holds or fees, or move cash against itself.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TransferAccountRulesTest {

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

    @ParameterizedTest
    @EnumSource(SystemAccount.class)
    void depositIntoASystemAccountIsRefused(SystemAccount kind) {
        AccountId system = ledger.systemAccount(kind, EUR);
        Map<AccountId, Money> before = systemBalances();
        String body = """
                {"account_id": "%s", "amount": {"value": 5000, "currency": "EUR"}}
                """.formatted(system);

        expectRefused(post("/v1/deposits", body), system, kind);

        assertThat(systemBalances()).isEqualTo(before);
    }

    @ParameterizedTest
    @EnumSource(SystemAccount.class)
    void withdrawalFromASystemAccountIsRefused(SystemAccount kind) {
        AccountId system = ledger.systemAccount(kind, EUR);
        Map<AccountId, Money> before = systemBalances();
        String body = """
                {"account_id": "%s", "amount": {"value": 1, "currency": "EUR"}}
                """.formatted(system);

        expectRefused(post("/v1/withdrawals", body), system, kind);

        assertThat(systemBalances()).isEqualTo(before);
    }

    @ParameterizedTest
    @EnumSource(SystemAccount.class)
    void transferFromASystemAccountIsRefused(SystemAccount kind) {
        AccountId system = ledger.systemAccount(kind, EUR);
        AccountId wallet = walletWith(0);
        Map<AccountId, Money> before = systemBalances();
        String body = """
                {"source_account_id": "%s", "destination_account_id": "%s",
                 "amount": {"value": 1, "currency": "EUR"}}
                """.formatted(system, wallet);

        expectRefused(post("/v1/transfers", body), system, kind);

        assertThat(systemBalances()).isEqualTo(before);
        assertThat(ledger.balanceOf(wallet)).isEqualTo(eur(0));
    }

    @ParameterizedTest
    @EnumSource(SystemAccount.class)
    void transferIntoASystemAccountIsRefused(SystemAccount kind) {
        AccountId system = ledger.systemAccount(kind, EUR);
        AccountId wallet = walletWith(5000);
        Map<AccountId, Money> before = systemBalances();
        String body = """
                {"source_account_id": "%s", "destination_account_id": "%s",
                 "amount": {"value": 5000, "currency": "EUR"}}
                """.formatted(wallet, system);

        expectRefused(post("/v1/transfers", body), system, kind);

        assertThat(systemBalances()).isEqualTo(before);
        assertThat(ledger.balanceOf(wallet)).isEqualTo(eur(5000));
    }

    // Merchants are paid into their balance account, and take money out of it, so both stay allowed.
    @Test
    void merchantBalancesCanReceiveAndSendMoney() {
        AccountId merchant = ledger.open(new OpenAccount(AccountType.MERCHANT_BALANCE, EUR, UUID.randomUUID()));
        AccountId wallet = walletWith(0);
        String deposit = """
                {"account_id": "%s", "amount": {"value": 3000, "currency": "EUR"}}
                """.formatted(merchant);
        String transfer = """
                {"source_account_id": "%s", "destination_account_id": "%s",
                 "amount": {"value": 1000, "currency": "EUR"}}
                """.formatted(merchant, wallet);
        String withdrawal = """
                {"account_id": "%s", "amount": {"value": 500, "currency": "EUR"}}
                """.formatted(merchant);

        post("/v1/deposits", deposit).expectStatus().isCreated();
        post("/v1/transfers", transfer).expectStatus().isCreated();
        post("/v1/withdrawals", withdrawal).expectStatus().isCreated();

        assertThat(ledger.balanceOf(merchant)).isEqualTo(eur(1500));
        assertThat(ledger.balanceOf(wallet)).isEqualTo(eur(1000));
    }

    // The idempotency key of a refused request isn't stored, so the same key can be used again.
    @Test
    void aRefusedRequestLeavesItsKeyUnused() {
        AccountId holds = ledger.systemAccount(SystemAccount.HOLDS, EUR);
        AccountId wallet = walletWith(0);
        String key = UUID.randomUUID().toString();
        String refused = """
                {"account_id": "%s", "amount": {"value": 100, "currency": "EUR"}}
                """.formatted(holds);
        String allowed = """
                {"account_id": "%s", "amount": {"value": 100, "currency": "EUR"}}
                """.formatted(wallet);

        post("/v1/deposits", key, refused).expectStatus().isEqualTo(422);
        post("/v1/deposits", key, allowed).expectStatus().isCreated();

        assertThat(ledger.balanceOf(wallet)).isEqualTo(eur(100));
    }

    private void expectRefused(RestTestClient.ResponseSpec response, AccountId system, SystemAccount kind) {
        String string = "account %s is a PLATFORM_%s account, allowed here: [CUSTOMER_WALLET, MERCHANT_BALANCE]";
        response.expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/account-not-allowed")
                .jsonPath("$.title")
                .isEqualTo("Account not allowed")
                .jsonPath("$.detail")
                .isEqualTo(string.formatted(system, kind.name()));
    }

    private Map<AccountId, Money> systemBalances() {
        return List.of(SystemAccount.values())
                .stream()
                .map(kind -> ledger.systemAccount(kind, EUR))
                .collect(Collectors.toMap(Function.identity(), ledger::balanceOf));
    }

    private RestTestClient.ResponseSpec post(String uri, String body) {
        return post(uri, UUID.randomUUID().toString(), body);
    }

    private RestTestClient.ResponseSpec post(String uri, String key, String body) {
        return client.post()
                .uri(uri)
                .header(Idempotency.HEADER, key)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange();
    }

    private AccountId walletWith(long cents) {
        AccountId wallet = ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
        if (cents > 0) {
            String body = """
                    {"account_id": "%s", "amount": {"value": %d, "currency": "EUR"}}
                    """.formatted(wallet, cents);
            post("/v1/deposits", body).expectStatus().isCreated();
        }
        return wallet;
    }

    private static Money eur(long cents) {
        return Money.of(cents, EUR);
    }
}
