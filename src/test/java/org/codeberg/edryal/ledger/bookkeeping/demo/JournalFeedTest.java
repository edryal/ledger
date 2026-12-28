package org.codeberg.edryal.ledger.bookkeeping.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Direction;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.codeberg.edryal.ledger.bookkeeping.PostEntry;
import org.codeberg.edryal.ledger.bookkeeping.PostResult;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.bookkeeping.demo.FeedEntry.FeedPosting;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;

/** Following the journal: which entries a reader gets, and how a browser receives them. */
// The demo profile turns the expiry job on. Spring keeps this context alive for later test classes, and a job running
// in the background would expire their payments before they check them, so it's turned off here.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.payments.expiry.enabled=false")
@ActiveProfiles("demo")
@Import(TestcontainersConfiguration.class)
class JournalFeedTest {

    private static final Currency EUR = Currency.getInstance("EUR");

    @LocalServerPort
    int port;

    @Autowired
    Ledger ledger;

    @Autowired
    JournalFeed feed;

    @Autowired
    JournalFeedRepository repository;

    @Autowired
    TransactionTemplate transaction;

    @Test
    void everyEntryIsReturnedOnceOldestFirst() {
        AccountId wallet = openWallet();
        var tail = new JournalTail(repository, now());

        String first = deposit(wallet, 1000);
        String second = deposit(wallet, 2500);
        assertThat(referencesOf(wallet, tail.next())).containsExactly(first, second);
        assertThat(referencesOf(wallet, tail.next())).isEmpty();

        String third = deposit(wallet, 300);
        assertThat(referencesOf(wallet, tail.next())).containsExactly(third);
        assertThat(referencesOf(wallet, tail.next())).isEmpty();
    }

    @Test
    void anEntryHasAllItsPostings() {
        AccountId wallet = openWallet();
        Instant since = now();
        String reference = deposit(wallet, 2599);

        FeedEntry entry = entriesOf(wallet, new JournalTail(repository, since).next()).getFirst();

        assertThat(entry.reference()).isEqualTo(reference);
        assertThat(entry.description()).isEqualTo("feed test");
        assertThat(entry.postedAt()).isBetween(since, now());
        UUID cash = ledger.systemAccount(SystemAccount.CASH, EUR).value();
        var amount = new MoneyBody(2599, EUR);
        assertThat(entry.postings()).containsExactly(
                new FeedPosting(cash, Direction.DEBIT, amount),
                new FeedPosting(wallet.value(), Direction.CREDIT, amount));
    }

    @Test
    void entriesFromBeforeAreLeftOut() {
        AccountId wallet = openWallet();
        deposit(wallet, 1000);
        Instant since = now().plus(1, ChronoUnit.MICROS);
        await().until(() -> now().isAfter(since));

        String later = deposit(wallet, 2000);

        assertThat(referencesOf(wallet, new JournalTail(repository, since).next())).containsExactly(later);
    }

    // The first entry gets its time, then its transaction stays open while a later one commits. Asking only for
    // entries after the last one would never return it.
    @Test
    void anEntryThatCommitsLateIsNotMissed() throws Exception {
        // Transfers between their own wallets, because deposits would wait for each other on the cash account.
        AccountId slowSource = openWallet();
        AccountId fastSource = openWallet();
        deposit(slowSource, 700);
        deposit(fastSource, 900);
        AccountId slowWallet = openWallet();
        AccountId fastWallet = openWallet();
        var tail = new JournalTail(repository, now());
        var posted = new CountDownLatch(1);
        var commit = new CountDownLatch(1);

        try (ExecutorService threads = Executors.newSingleThreadExecutor()) {
            Future<String> slow = threads.submit(() -> transaction.execute(status -> {
                String reference = transfer(slowSource, slowWallet, 700);
                posted.countDown();
                awaitLatch(commit);
                return reference;
            }));
            try {
                awaitLatch(posted);
                String fast = transfer(fastSource, fastWallet, 900);

                assertThat(referencesOf(fastWallet, tail.next())).containsExactly(fast);
                commit.countDown();
                String late = slow.get();

                List<FeedEntry> next = tail.next();
                assertThat(referencesOf(slowWallet, next)).containsExactly(late);
                assertThat(referencesOf(fastWallet, next)).isEmpty();
            } finally {
                commit.countDown();
            }
        }
    }

    @Test
    void aBrowserGetsTheHistoryAndThenNewEntries() throws Exception {
        AccountId wallet = openWallet();
        Instant since = now();
        String before = deposit(wallet, 1000);

        try (Browser browser = new Browser(since)) {
            assertThat(browser.contentType).startsWith("text/event-stream");
            ServerEvent history = browser.nextEvent();
            assertThat(history.name()).isEqualTo("history");
            assertThat(history.references()).contains(before);

            String after = deposit(wallet, 2000);
            ServerEvent live = browser.nextEventWith(after);
            assertThat(live.name()).isEqualTo("entries");
            assertThat(live.references()).doesNotContain(before);
            // The same JSON as the public API, so the page reads both the same way.
            List<Integer> amounts = JsonPath
                    .read(live.data(), "$[?(@.reference == '%s')].postings[*].amount.value".formatted(after));
            assertThat(amounts).containsExactly(2000, 2000);
            List<String> accounts = JsonPath
                    .read(live.data(), "$[?(@.reference == '%s')].postings[*].account_id".formatted(after));
            assertThat(accounts).contains(wallet.toString());
        }
    }

    @Test
    void theHistoryIsSentEvenWhenItIsEmpty() throws Exception {
        try (Browser browser = new Browser(now().plus(Duration.ofDays(1)))) {
            assertThat(browser.nextEvent()).isEqualTo(new ServerEvent("history", "[]"));
        }
    }

    @Test
    void aBrowserThatLeavesIsForgotten() throws Exception {
        // Streams of earlier tests may still be waiting for their next heartbeat to notice.
        await().atMost(Duration.ofSeconds(15)).until(() -> feed.openStreams() == 0);
        try (Browser browser = new Browser(now())) {
            browser.nextEvent();
            assertThat(feed.openStreams()).isEqualTo(1);
        }
        await().atMost(Duration.ofSeconds(15)).until(() -> feed.openStreams() == 0);
    }

    // Its own feed, so the one of the shared context keeps running.
    @Test
    void stoppingEndsOpenStreams() {
        var ownFeed = new JournalFeed(repository);
        ownFeed.open(now());
        ownFeed.open(now());
        assertThat(ownFeed.openStreams()).isEqualTo(2);

        ownFeed.stop();

        await().atMost(Duration.ofSeconds(5)).until(() -> ownFeed.openStreams() == 0);
    }

    @Test
    void sinceIsRequiredAndMustBeATime() throws Exception {
        assertThat(statusOf("")).isEqualTo(400);
        assertThat(statusOf("?since=yesterday")).isEqualTo(400);
    }

    private int statusOf(String query) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(feedUri(query)).build();
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private URI feedUri(String query) {
        return URI.create("http://localhost:" + port + "/demo/api/ledger/journal-feed" + query);
    }

    private record ServerEvent(String name, String data) {

        List<String> references() {
            return JsonPath.read(data, "$[*].reference");
        }
    }

    /** Reads the stream like a browser's EventSource. */
    private class Browser implements AutoCloseable {

        final String contentType;
        private final HttpClient http = HttpClient.newHttpClient();
        private final BufferedReader lines;

        Browser(Instant since) throws Exception {
            HttpRequest request = HttpRequest.newBuilder(feedUri("?since=" + since)).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            assertThat(response.statusCode()).isEqualTo(200);
            contentType = response.headers().firstValue("Content-Type").orElseThrow();
            lines = new BufferedReader(new InputStreamReader(response.body()));
        }

        /** The next event. Heartbeats are comments, which start with a colon, and are skipped. */
        ServerEvent nextEvent() throws IOException {
            String name = null;
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                if (line.startsWith("event:")) {
                    name = line.substring("event:".length()).strip();
                } else if (line.startsWith("data:")) {
                    return new ServerEvent(name, line.substring("data:".length()).strip());
                }
            }
            throw new IOException("the stream ended");
        }

        /** Other tests in the same database may post too, so events without the reference are skipped. */
        ServerEvent nextEventWith(String reference) throws IOException {
            ServerEvent event = nextEvent();
            while (!event.references().contains(reference)) {
                event = nextEvent();
            }
            return event;
        }

        @Override
        public void close() throws IOException {
            lines.close();
            http.shutdownNow();
        }
    }

    private static List<String> referencesOf(AccountId account, List<FeedEntry> entries) {
        return entriesOf(account, entries).stream().map(FeedEntry::reference).toList();
    }

    private static List<FeedEntry> entriesOf(AccountId account, List<FeedEntry> entries) {
        return entries.stream()
                .filter(
                        entry -> entry.postings()
                                .stream()
                                .anyMatch(posting -> posting.accountId().equals(account.value())))
                .toList();
    }

    private AccountId openWallet() {
        return ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
    }

    /** @return the entry's reference */
    private String deposit(AccountId wallet, long cents) {
        Money amount = Money.of(cents, EUR);
        return post(
                new Posting(ledger.systemAccount(SystemAccount.CASH, EUR), Direction.DEBIT, amount),
                new Posting(wallet, Direction.CREDIT, amount));
    }

    /** @return the entry's reference */
    private String transfer(AccountId from, AccountId to, long cents) {
        Money amount = Money.of(cents, EUR);
        return post(new Posting(from, Direction.DEBIT, amount), new Posting(to, Direction.CREDIT, amount));
    }

    private String post(Posting... postings) {
        String reference = "test:" + UUID.randomUUID();
        PostResult result = ledger.post(new PostEntry(reference, "feed test", List.of(postings)));
        assertThat(result).isInstanceOf(PostResult.Posted.class);
        return reference;
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
