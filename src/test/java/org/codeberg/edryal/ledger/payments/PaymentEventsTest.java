package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.eur;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.newKey;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.payments.PaymentFixtures.TestMerchant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.modulith.events.CompletedEventPublications;
import org.springframework.modulith.events.EventPublication;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * Which events each payment change publishes, with which data, and that failed or replayed requests publish none.
 *
 * <p>The recorder is an {@code @ApplicationModuleListener}, like the webhooks module will be. Spring Modulith first
 * stores each event in {@code event_publication}, in the business transaction. After the commit it calls the
 * listener asynchronously, on another thread. So tests check two things:
 * <ul>
 * <li>the stored publications, written synchronously, which also shows when nothing was published
 * <li>the events the recorder received, waited for with Awaitility, for their exact content
 * </ul>
 * Events are always filtered by the test's own payment, because a late delivery from an earlier test can still arrive.
 */
@SpringBootTest
@Import({ TestcontainersConfiguration.class, PaymentEventsTest.RecorderConfiguration.class })
class PaymentEventsTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class RecorderConfiguration {

        @Bean
        EventRecorder eventRecorder() {
            return new EventRecorder();
        }
    }

    // Spring wraps this bean in a proxy because of the listener's @Transactional and @Async. Fields read through
    // the proxy would be the proxy's own, empty ones, so everything goes through methods.
    static class EventRecorder {

        private final List<PaymentEvent> events = new CopyOnWriteArrayList<>();
        private final List<String> threads = new CopyOnWriteArrayList<>();

        @ApplicationModuleListener
        synchronized void on(PaymentEvent event) {
            events.add(event);
            threads.add(Thread.currentThread().getName());
        }

        synchronized void clear() {
            events.clear();
            threads.clear();
        }

        List<PaymentEvent> forPayment(PaymentId id) {
            return events.stream().filter(event -> event.paymentId().equals(id)).toList();
        }

        synchronized List<String> threadsFor(PaymentId id) {
            List<String> result = new ArrayList<>();
            for (int i = 0; i < events.size(); i++) {
                if (events.get(i).paymentId().equals(id)) {
                    result.add(threads.get(i));
                }
            }
            return result;
        }
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    EventRecorder recorder;

    @Autowired
    PaymentRepository payments;

    @Autowired
    AuthorizationExpiry expiry;

    @Autowired
    CompletedEventPublications completedPublications;

    PaymentFixtures fixtures;
    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
        fixtures = new PaymentFixtures(client, ledger, jdbc);
        recorder.clear();
    }

    @Test
    void authorizePublishesAuthorized() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);

        String json = fixtures.authorizeJson(coffeeShop, catalin, 2599);

        PaymentId id = paymentId(json);
        var expected = new PaymentEvent.Authorized(
                id,
                coffeeShop.id(),
                catalin,
                eur(2599),
                eur(61),
                Instant.parse(JsonPath.read(json, "$.created_at")));
        assertThat(storedTypes(id)).containsExactly(PaymentEvent.Authorized.class.getName());
        assertThat(awaitEvents(id, 1)).containsExactly(expected);
    }

    @Test
    void declinePublishesDeclined() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(1000);

        String json = fixtures.authorizeJson(coffeeShop, catalin, 2599);

        PaymentId id = paymentId(json);
        var expected = new PaymentEvent.Declined(
                id,
                coffeeShop.id(),
                catalin,
                eur(2599),
                Instant.parse(JsonPath.read(json, "$.created_at")));
        assertThat(storedTypes(id)).containsExactly(PaymentEvent.Declined.class.getName());
        assertThat(awaitEvents(id, 1)).containsExactly(expected);
    }

    @Test
    void capturePublishesCaptured() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);

        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);

        var expected = new PaymentEvent.Captured(id, coffeeShop.id(), eur(2599), eur(61), eur(2538), updatedAt(id));
        assertThat(storedTypes(id))
                .containsExactly(PaymentEvent.Authorized.class.getName(), PaymentEvent.Captured.class.getName());
        assertThat(awaitEvents(id, 2)).contains(expected);
    }

    @Test
    void voidPublishesVoided() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);

        fixtures.voidPayment(coffeeShop.apiKey(), newKey(), id).expectStatus().isOk();

        var expected = new PaymentEvent.Voided(id, coffeeShop.id(), eur(2599), updatedAt(id));
        assertThat(storedTypes(id))
                .containsExactly(PaymentEvent.Authorized.class.getName(), PaymentEvent.Voided.class.getName());
        assertThat(awaitEvents(id, 2)).contains(expected);
    }

    @Test
    void expiryPublishesExpired() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        fixtures.makeDue(id);

        expiry.tryExpire(id, Instant.now());

        var expected = new PaymentEvent.Expired(id, coffeeShop.id(), eur(2599), updatedAt(id));
        assertThat(storedTypes(id))
                .containsExactly(PaymentEvent.Authorized.class.getName(), PaymentEvent.Expired.class.getName());
        assertThat(awaitEvents(id, 2)).contains(expected);
    }

    @Test
    void refundsPublishRefundedWithTheRunningTotal() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);

        String first = refundJson(coffeeShop, id, 1000);
        String second = refundJson(coffeeShop, id, 500);

        var expectedFirst = new PaymentEvent.Refunded(
                id,
                coffeeShop.id(),
                refundId(first),
                eur(1000),
                eur(1000),
                Instant.parse(JsonPath.read(first, "$.created_at")));
        var expectedSecond = new PaymentEvent.Refunded(
                id,
                coffeeShop.id(),
                refundId(second),
                eur(500),
                eur(1500),
                Instant.parse(JsonPath.read(second, "$.created_at")));
        assertThat(storedTypes(id)).hasSize(4)
                .endsWith(PaymentEvent.Refunded.class.getName(), PaymentEvent.Refunded.class.getName());
        assertThat(awaitEvents(id, 4)).contains(expectedFirst, expectedSecond);
    }

    @Test
    void aFullLifecyclePublishesOneEventPerChangeInOrder() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        fixtures.deposit(coffeeShop.balanceAccount(), 61);
        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);

        refundJson(coffeeShop, id, 599);
        refundJson(coffeeShop, id, 2000);

        assertThat(storedTypes(id)).containsExactly(
                PaymentEvent.Authorized.class.getName(),
                PaymentEvent.Captured.class.getName(),
                PaymentEvent.Refunded.class.getName(),
                PaymentEvent.Refunded.class.getName());
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("REFUNDED");
    }

    @Test
    void listenersRunAsynchronouslyAfterTheCommit() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);

        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);

        // Spring Modulith turns on async execution, so the listener runs on its own thread, never the request's.
        awaitEvents(id, 1);
        assertThat(recorder.threadsFor(id)).hasSize(1).doesNotContain(Thread.currentThread().getName());
    }

    @Test
    void requestsRefusedBeforeAnyChangePublishNothing() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        TestMerchant bakery = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        long before = publicationCount();

        fixtures.authorize("sk_test_unknown", newKey(), catalin, 2599).expectStatus().isUnauthorized();
        fixtures.authorize(coffeeShop.apiKey(), newKey(), catalin, 25).expectStatus().isEqualTo(422);
        fixtures.authorize(coffeeShop.apiKey(), newKey(), AccountId.newId(), 2599).expectStatus().isNotFound();
        fixtures.capture(bakery.apiKey(), newKey(), id).expectStatus().isNotFound();
        fixtures.voidPayment(bakery.apiKey(), newKey(), id).expectStatus().isNotFound();
        fixtures.refund(coffeeShop.apiKey(), newKey(), id, 1000).expectStatus().isEqualTo(409);

        assertThat(publicationCount()).isEqualTo(before);
        assertThat(storedTypes(id)).containsExactly(PaymentEvent.Authorized.class.getName());
    }

    @Test
    void invalidRequestsPublishNothing() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);
        String key = newKey();
        fixtures.authorize(coffeeShop.apiKey(), key, catalin, 1000).expectStatus().isCreated();
        long before = publicationCount();

        String usdPayment = """
                {"customer_account_id": "%s", "amount": {"value": 2599, "currency": "USD"}}
                """.formatted(catalin);
        fixtures.post("/v1/payments", coffeeShop.apiKey(), newKey(), usdPayment)
                .expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/currency-mismatch");
        String usdRefund = """
                {"amount": {"value": 1000, "currency": "USD"}}
                """;
        fixtures.post("/v1/payments/" + id + "/refunds", coffeeShop.apiKey(), newKey(), usdRefund)
                .expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/currency-mismatch");
        fixtures.authorize(coffeeShop.apiKey(), key, catalin, 2000)
                .expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/idempotency-key-reused");
        client.post()
                .uri("/v1/payments/{id}/refunds", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + coffeeShop.apiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"amount": {"value": 1000, "currency": "EUR"}}
                        """)
                .exchange()
                .expectStatus()
                .isBadRequest()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/missing-idempotency-key");
        String negativeRefund = """
                {"amount": {"value": -1000, "currency": "EUR"}}
                """;
        fixtures.post("/v1/payments/" + id + "/refunds", coffeeShop.apiKey(), newKey(), negativeRefund)
                .expectStatus()
                .isBadRequest();

        assertThat(publicationCount()).isEqualTo(before);
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("CAPTURED");
    }

    @Test
    void invalidTransitionsPublishNothing() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        fixtures.voidPayment(coffeeShop.apiKey(), newKey(), id).expectStatus().isOk();
        long before = publicationCount();

        fixtures.capture(coffeeShop.apiKey(), newKey(), id).expectStatus().isEqualTo(409);
        fixtures.voidPayment(coffeeShop.apiKey(), newKey(), id).expectStatus().isEqualTo(409);
        assertThat(expiry.tryExpire(id, Instant.now())).isFalse();

        assertThat(publicationCount()).isEqualTo(before);
    }

    @Test
    void captureAfterExpiryPublishesNothing() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        fixtures.makeDue(id);
        long before = publicationCount();

        fixtures.capture(coffeeShop.apiKey(), newKey(), id).expectStatus().isEqualTo(409);

        assertThat(publicationCount()).isEqualTo(before);
    }

    // These refunds change the payment and are flushed before they are refused, so it's the rollback that keeps
    // their events from being stored.
    @Test
    void refusedRefundsPublishNothing() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);
        long before = publicationCount();

        fixtures.refund(coffeeShop.apiKey(), newKey(), id, 2599)
                .expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/insufficient-funds");
        fixtures.refund(coffeeShop.apiKey(), newKey(), id, 2600)
                .expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/refund-exceeds-captured");

        assertThat(publicationCount()).isEqualTo(before);
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("CAPTURED");
    }

    @Test
    void replayedRequestsPublishNothing() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        String authorizeKey = newKey();
        String captureKey = newKey();
        String refundKey = newKey();

        String json = fixtures.authorize(coffeeShop.apiKey(), authorizeKey, catalin, 2599)
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        PaymentId id = paymentId(json);
        fixtures.authorize(coffeeShop.apiKey(), authorizeKey, catalin, 2599).expectStatus().isCreated();
        fixtures.capture(coffeeShop.apiKey(), captureKey, id).expectStatus().isOk();
        fixtures.capture(coffeeShop.apiKey(), captureKey, id).expectStatus().isOk();
        fixtures.refund(coffeeShop.apiKey(), refundKey, id, 1000).expectStatus().isCreated();
        fixtures.refund(coffeeShop.apiKey(), refundKey, id, 1000).expectStatus().isCreated();

        assertThat(storedTypes(id)).containsExactly(
                PaymentEvent.Authorized.class.getName(),
                PaymentEvent.Captured.class.getName(),
                PaymentEvent.Refunded.class.getName());
    }

    @Test
    void concurrentCaptureAndVoidPublishExactlyOneEvent() throws Exception {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);

        List<Callable<Integer>> attempts = List.of(
                () -> status(fixtures.capture(coffeeShop.apiKey(), newKey(), id)),
                () -> status(fixtures.voidPayment(coffeeShop.apiKey(), newKey(), id)));
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (Future<Integer> future : pool.invokeAll(attempts)) {
                statuses.add(future.get());
            }
        }

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        String status = fixtures.status(coffeeShop, id);
        Class<?> winner = status.equals("CAPTURED") ? PaymentEvent.Captured.class : PaymentEvent.Voided.class;
        assertThat(storedTypes(id)).containsExactly(PaymentEvent.Authorized.class.getName(), winner.getName());
    }

    // The registry stores each event as JSON and reads it back for retries. Reading it back must give an equal event.
    @Test
    void storedEventsReadBackEqualAndAreCompletedAfterDelivery() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);

        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);

        List<PaymentEvent> delivered = awaitEvents(id, 2);
        await().atMost(Duration.ofSeconds(5)).until(() -> completedEventsFor(id).size() == 2);
        assertThat(completedEventsFor(id)).containsExactlyInAnyOrderElementsOf(delivered);
    }

    private List<PaymentEvent> awaitEvents(PaymentId id, int count) {
        await().atMost(Duration.ofSeconds(5)).until(() -> recorder.forPayment(id).size() >= count);
        List<PaymentEvent> events = recorder.forPayment(id);
        assertThat(events).hasSize(count);
        return events;
    }

    /**
     * The event types stored for this payment and the test's recorder, oldest first. Written in the business
     * transaction, so never late. Other listeners, like the webhooks one, get rows of their own.
     */
    private List<String> storedTypes(PaymentId id) {
        String sql = """
                SELECT event_type
                FROM event_publication
                WHERE serialized_event LIKE :pattern AND listener_id LIKE '%EventRecorder%'
                ORDER BY publication_date
                """;
        return jdbc.sql(sql).param("pattern", "%" + id + "%").query(String.class).list();
    }

    private long publicationCount() {
        String sql = "SELECT count(*) FROM event_publication";
        return jdbc.sql(sql).query(Long.class).single();
    }

    /**
     * This payment's events, read back through the registry from the test recorder's completed publications. Other
     * listeners, like the webhooks one, have publications of their own.
     */
    private List<Object> completedEventsFor(PaymentId id) {
        String sql = "SELECT id FROM event_publication WHERE listener_id LIKE '%EventRecorder%'";
        Set<UUID> recorderPublications = Set.copyOf(jdbc.sql(sql).query(UUID.class).list());
        return completedPublications.findAll()
                .stream()
                .filter(publication -> recorderPublications.contains(publication.getIdentifier()))
                .map(EventPublication::getEvent)
                .filter(event -> event instanceof PaymentEvent paymentEvent && paymentEvent.paymentId().equals(id))
                .toList();
    }

    private String refundJson(TestMerchant merchant, PaymentId id, long cents) {
        return fixtures.refund(merchant.apiKey(), newKey(), id, cents)
                .expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    private Instant updatedAt(PaymentId id) {
        return payments.findById(id.value()).orElseThrow().updatedAt();
    }

    private static PaymentId paymentId(String json) {
        String id = JsonPath.read(json, "$.id");
        return new PaymentId(UUID.fromString(id));
    }

    private static RefundId refundId(String json) {
        String id = JsonPath.read(json, "$.id");
        return new RefundId(UUID.fromString(id));
    }

    private static int status(RestTestClient.ResponseSpec response) {
        return response.expectBody(String.class).returnResult().getStatus().value();
    }
}
