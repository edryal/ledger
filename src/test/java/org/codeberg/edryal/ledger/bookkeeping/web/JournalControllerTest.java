package org.codeberg.edryal.ledger.bookkeeping.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.codeberg.edryal.ledger.bookkeeping.PostEntry;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.bookkeeping.application.Cursor;
import org.codeberg.edryal.ledger.common.Money;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * {@code GET /v1/journal-entries}. All test classes share one database, so tests only look at the entries they just
 * posted, which are the newest ones, or walk a window they control with a cursor.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class JournalControllerTest {

    private static final Currency EUR = Currency.getInstance("EUR");

    @Autowired
    WebApplicationContext context;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient jdbc;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
    }

    @Test
    void pagesThroughTheJournalNewestFirst() {
        AccountId wallet = openWallet();
        List<String> posted = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            posted.add(deposit(wallet, i * 100L));
        }

        List<String> references = new ArrayList<>();
        String cursor = null;
        for (int page = 0; page < 3; page++) {
            String json = journal("?limit=2" + (cursor == null ? "" : "&cursor=" + cursor));
            List<String> pageReferences = JsonPath.read(json, "$.data[*].reference");
            assertThat(pageReferences).hasSize(2);
            references.addAll(pageReferences);
            cursor = JsonPath.read(json, "$.next_cursor");
            assertThat(cursor).isNotNull();
        }

        assertThat(references.subList(0, 5)).containsExactlyElementsOf(posted.reversed());
    }

    @Test
    void eachEntryHasAllItsPostings() {
        AccountId catalin = openWallet();
        AccountId bob = openWallet();
        AccountId cash = ledger.systemAccount(SystemAccount.CASH, EUR);
        String reference = "split:" + UUID.randomUUID();
        var entry = new PostEntry(
                reference,
                "Salary for two",
                List.of(
                        Posting.debit(cash, eur(10000)),
                        Posting.credit(catalin, eur(6000)),
                        Posting.credit(bob, eur(4000))));
        ledger.post(entry);

        String json = journal("?limit=1");

        assertThat((String) JsonPath.read(json, "$.data[0].reference")).isEqualTo(reference);
        assertThat((String) JsonPath.read(json, "$.data[0].description")).isEqualTo("Salary for two");
        assertThat((String) JsonPath.read(json, "$.data[0].posted_at")).isNotNull();
        List<Map<String, Object>> postings = JsonPath.read(json, "$.data[0].postings");
        assertThat(postings).hasSize(3);
        // Debits first, like GET /v1/journal-entries/{id}.
        assertThat(postings.get(0)).containsEntry("account_id", cash.toString()).containsEntry("direction", "DEBIT");
        assertThat(JsonPath.<Integer>read(json, "$.data[0].postings[0].amount.value")).isEqualTo(10000);
        List<String> creditAccounts = JsonPath.read(json, "$.data[0].postings[1:3].account_id");
        assertThat(creditAccounts).containsExactlyInAnyOrder(catalin.toString(), bob.toString());
        List<String> creditDirections = JsonPath.read(json, "$.data[0].postings[1:3].direction");
        assertThat(creditDirections).containsOnly("CREDIT");
        List<Integer> creditAmounts = JsonPath.read(json, "$.data[0].postings[1:3].amount.value");
        assertThat(creditAmounts).containsExactlyInAnyOrder(6000, 4000);
    }

    @Test
    void listedEntryEqualsTheSingleEntryEndpoint() {
        AccountId wallet = openWallet();
        deposit(wallet, 2599);

        String listed = journal("?limit=1");
        String id = JsonPath.read(listed, "$.data[0].id");
        String single = client.get()
                .uri("/v1/journal-entries/{id}", id)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        Map<String, Object> listedEntry = JsonPath.read(listed, "$.data[0]");
        Map<String, Object> singleEntry = JsonPath.read(single, "$");
        assertThat(listedEntry).isEqualTo(singleEntry);
    }

    // Entries posted in the same microsecond are ordered by ID, and the cursor carries the ID, so paging through
    // them neither skips nor repeats one.
    @Test
    void entriesWithTheSameTimeAreOrderedByIdAcrossPages() {
        AccountId wallet = openWallet();
        deposit(wallet, 1000);
        Instant sameTime = Instant.parse("2000-01-01T00:00:00Z");
        UUID first = insertEntryAt(sameTime, wallet);
        UUID second = insertEntryAt(sameTime, wallet);
        // PostgreSQL compares UUIDs byte by byte, which is the order of their hex strings. UUID.compareTo compares
        // signed longs, so it would put "aa65..." before "2962...".
        UUID higher = first.toString().compareTo(second.toString()) > 0 ? first : second;
        UUID lower = higher.equals(first) ? second : first;
        String justAfter = new Cursor(sameTime.plusNanos(1_000), new UUID(0, 0)).encode();

        String page1 = journal("?limit=1&cursor=" + justAfter);
        String page2 = journal("?limit=1&cursor=" + JsonPath.read(page1, "$.next_cursor"));

        assertThat((String) JsonPath.read(page1, "$.data[0].id")).isEqualTo(higher.toString());
        assertThat((String) JsonPath.read(page2, "$.data[0].id")).isEqualTo(lower.toString());
    }

    @Test
    void theLastPageHasNoCursor() {
        String beforeEverything = new Cursor(Instant.parse("1990-01-01T00:00:00Z"), new UUID(0, 0)).encode();

        client.get()
                .uri("/v1/journal-entries?cursor=" + beforeEverything)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.data")
                .isEmpty()
                .jsonPath("$.next_cursor")
                .doesNotExist();
    }

    @Test
    void defaultPageIs50Entries() {
        AccountId wallet = openWallet();
        for (int i = 0; i < 51; i++) {
            deposit(wallet, 100);
        }

        String json = journal("");

        assertThat(JsonPath.<List<Object>>read(json, "$.data")).hasSize(50);
        assertThat((String) JsonPath.read(json, "$.next_cursor")).isNotNull();
    }

    @Test
    void limitOutOfRangeIs400() {
        client.get().uri("/v1/journal-entries?limit=0").exchange().expectStatus().isBadRequest();
        client.get().uri("/v1/journal-entries?limit=101").exchange().expectStatus().isBadRequest();
        client.get().uri("/v1/journal-entries?limit=100").exchange().expectStatus().isOk();
    }

    @Test
    void invalidCursorIs400() {
        client.get()
                .uri("/v1/journal-entries?cursor=not-a-cursor")
                .exchange()
                .expectStatus()
                .isBadRequest()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/invalid-cursor");
    }

    // Statement cursors are encoded the same way, so old ones keep working after Cursor's field was renamed.
    @Test
    void statementCursorsStillWork() {
        AccountId wallet = openWallet();
        deposit(wallet, 100);
        deposit(wallet, 200);

        String first = client.get()
                .uri("/v1/accounts/{id}/postings?limit=1", wallet)
                .exchange()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        String cursor = JsonPath.read(first, "$.next_cursor");

        client.get()
                .uri("/v1/accounts/{id}/postings?limit=1&cursor=" + cursor, wallet)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.data[0].amount.value")
                .isEqualTo(100);
    }

    private String journal(String query) {
        return client.get()
                .uri("/v1/journal-entries" + query)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    // A balanced entry that moves nothing (Dr and Cr the same account), at a chosen time. Entries can't be deleted,
    // so it stays, but it changes no balance and every integrity check still passes.
    private UUID insertEntryAt(Instant postedAt, AccountId account) {
        UUID entryId = UUID.randomUUID();
        String entrySql = """
                INSERT INTO journal_entries (id, reference, description, posted_at)
                VALUES (:id, :reference, 'same time', :postedAt)
                """;
        jdbc.sql(entrySql)
                .param("id", entryId)
                .param("reference", "same-time:" + entryId)
                .param("postedAt", postedAt.atOffset(ZoneOffset.UTC))
                .update();

        String postingSql = """
                INSERT INTO postings (id, entry_id, account_id, direction, amount, currency, posted_at)
                VALUES (:id, :entryId, :accountId, :direction, 100, 'EUR', :postedAt)
                """;
        for (String direction : List.of("DEBIT", "CREDIT")) {
            jdbc.sql(postingSql)
                    .param("id", UUID.randomUUID())
                    .param("entryId", entryId)
                    .param("accountId", account.value())
                    .param("direction", direction)
                    .param("postedAt", postedAt.atOffset(ZoneOffset.UTC))
                    .update();
        }
        return entryId;
    }

    private AccountId openWallet() {
        return ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
    }

    private String deposit(AccountId wallet, long cents) {
        AccountId cash = ledger.systemAccount(SystemAccount.CASH, EUR);
        String reference = "deposit:" + UUID.randomUUID();
        var command = new PostEntry(
                reference,
                "deposit",
                List.of(Posting.debit(cash, eur(cents)), Posting.credit(wallet, eur(cents))));
        ledger.post(command);
        return reference;
    }

    private static Money eur(long cents) {
        return Money.of(cents, EUR);
    }
}
