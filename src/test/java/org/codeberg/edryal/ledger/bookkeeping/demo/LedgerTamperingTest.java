package org.codeberg.edryal.ledger.bookkeeping.demo;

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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.jayway.jsonpath.JsonPath;

/**
 * The demo's tampering endpoints, and that the integrity check catches what they do. Every test that tampers repairs
 * in {@code finally}, because the other tests in this context expect a healthy ledger.
 */
// The demo profile turns the expiry job on. Spring keeps this context alive for later test classes, and a job running
// in the background would expire their payments before they check them, so it's turned off here.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.payments.expiry.enabled=false")
@ActiveProfiles("demo")
@Import(TestcontainersConfiguration.class)
class LedgerTamperingTest {

    private static final Currency EUR = Currency.getInstance("EUR");

    @LocalServerPort
    int port;

    @Autowired
    Ledger ledger;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @Test
    void theIntegrityCheckNamesATamperedAccount() {
        AccountId bob = walletWith(2599);
        try {
            tamper(bob, 100000).expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.account_id")
                    .isEqualTo(bob.toString())
                    .jsonPath("$.stored_balance.value")
                    .isEqualTo(102599);

            String health = ledgerHealth(503);
            assertThat((String) JsonPath.read(health, "$.status")).isEqualTo("DOWN");
            List<String> problems = JsonPath.read(health, "$.details.problems");
            assertThat(problems)
                    .contains("account %s has stored balance 102599 but postings sum to 2599".formatted(bob));
            // Only the stored copy changed. The ledger's own reads see the tampered value too.
            assertThat(ledger.balanceOf(bob)).isEqualTo(eur(102599));
        } finally {
            repair(bob).expectStatus().isOk();
        }
    }

    @Test
    void repairRebuildsTheBalanceFromThePostings() {
        AccountId bob = walletWith(2599);
        try {
            tamper(bob, 100000).expectStatus().isOk();
        } finally {
            repair(bob).expectStatus()
                    .isOk()
                    .expectBody()
                    .jsonPath("$.stored_balance.value")
                    .isEqualTo(2599)
                    .jsonPath("$.stored_balance.currency")
                    .isEqualTo("EUR");
        }

        assertThat(ledger.balanceOf(bob)).isEqualTo(eur(2599));
        assertThat((String) JsonPath.read(ledgerHealth(200), "$.status")).isEqualTo("UP");
    }

    @Test
    void repairCanRunAnyNumberOfTimes() {
        AccountId bob = walletWith(2599);

        repair(bob).expectStatus().isOk().expectBody().jsonPath("$.stored_balance.value").isEqualTo(2599);
        repair(bob).expectStatus().isOk().expectBody().jsonPath("$.stored_balance.value").isEqualTo(2599);

        assertThat(ledger.balanceOf(bob)).isEqualTo(eur(2599));
        assertThat((String) JsonPath.read(ledgerHealth(200), "$.status")).isEqualTo("UP");
    }

    // Cash is an asset, so debits are its normal side. A repair with the wrong rule would flip its sign.
    @Test
    void repairUsesEachAccountsNormalSide() {
        walletWith(1000);
        AccountId cash = ledger.systemAccount(SystemAccount.CASH, EUR);
        Money before = ledger.balanceOf(cash);

        repair(cash).expectStatus().isOk();

        assertThat(ledger.balanceOf(cash)).isEqualTo(before);
    }

    @Test
    void systemAccountsAreNotTamperedWith() {
        AccountId holds = ledger.systemAccount(SystemAccount.HOLDS, EUR);
        Money before = ledger.balanceOf(holds);

        tamper(holds, 100).expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/tampering-refused");

        assertThat(ledger.balanceOf(holds)).isEqualTo(before);
    }

    @Test
    void unknownAccountsAre404() {
        AccountId unknown = AccountId.newId();

        tamper(unknown, 100).expectStatus().isNotFound();
        repair(unknown).expectStatus().isNotFound();
    }

    @Test
    void tamperAmountMustBePositive() {
        AccountId bob = walletWith(2599);

        tamper(bob, 0).expectStatus().isBadRequest();
        tamper(bob, -500).expectStatus().isBadRequest();

        assertThat(ledger.balanceOf(bob)).isEqualTo(eur(2599));
    }

    @Test
    void theDatabaseRefusesToRewriteHistory() {
        AccountId bob = walletWith(2599);
        String entryId = latestEntryId();

        client.post()
                .uri("/demo/api/ledger/journal-entries/{id}/rewrite", entryId)
                .exchange()
                .expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/append-only")
                .jsonPath("$.detail")
                .isEqualTo("postings is append-only: UPDATE is not allowed");

        client.get()
                .uri("/v1/journal-entries/{id}", entryId)
                .exchange()
                .expectBody()
                .jsonPath("$.postings[*].amount.value")
                .isEqualTo(List.of(2599, 2599));
        assertThat(ledger.balanceOf(bob)).isEqualTo(eur(2599));
        assertThat((String) JsonPath.read(ledgerHealth(200), "$.status")).isEqualTo("UP");
    }

    @Test
    void rewritingAnUnknownEntryIs404() {
        client.post()
                .uri("/demo/api/ledger/journal-entries/{id}/rewrite", UUID.randomUUID())
                .exchange()
                .expectStatus()
                .isNotFound();
    }

    private RestTestClient.ResponseSpec tamper(AccountId account, long amount) {
        return client.post()
                .uri("/demo/api/ledger/accounts/{id}/tamper", account)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"amount\": %d}".formatted(amount))
                .exchange();
    }

    private RestTestClient.ResponseSpec repair(AccountId account) {
        return client.post().uri("/demo/api/ledger/accounts/{id}/repair", account).exchange();
    }

    private String ledgerHealth(int expectedStatus) {
        return client.get()
                .uri("/actuator/health/ledger")
                .exchange()
                .expectStatus()
                .isEqualTo(expectedStatus)
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    private String latestEntryId() {
        String json = client.get()
                .uri("/v1/journal-entries?limit=1")
                .exchange()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return JsonPath.read(json, "$.data[0].id");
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

    private static Money eur(long cents) {
        return Money.of(cents, EUR);
    }
}
