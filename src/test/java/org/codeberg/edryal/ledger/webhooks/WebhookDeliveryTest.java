package org.codeberg.edryal.ledger.webhooks;

import static java.util.stream.Collectors.toMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.codeberg.edryal.ledger.payments.PaymentEvent;
import org.codeberg.edryal.ledger.payments.PaymentId;
import org.codeberg.edryal.ledger.webhooks.WebhookDeliveryController.DeliveryListResponse;
import org.codeberg.edryal.ledger.webhooks.WebhookDeliveryController.DeliveryResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.json.JsonContent;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;

import tools.jackson.databind.json.JsonMapper;

/**
 * Payment events through to the merchant's receiver: the listener writes deliveries, the test calls the dispatcher
 * (the scheduler is off in tests) with the time it wants, and a real HTTP server on localhost receives them.
 *
 * <p>Webhook bodies are what merchants parse, so they are compared as JSON, whole. The deliveries API is read into its
 * own response records, so assertions are typed: {@code delivery.status()} is a {@link DeliveryStatus}.
 *
 * <p>All test classes share one database and the dispatcher sends every due delivery, so each test only looks at its
 * own merchant's deliveries, and removes its endpoint afterwards so its leftovers are cancelled.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WebhookDeliveryTest {

    private static final Currency EUR = Currency.getInstance("EUR");
    private static final Instant LONG_AGO = Instant.parse("2000-01-01T00:00:00Z");

    /** Reads a missing path as null instead of throwing, for searching bodies of different types. */
    private static final Configuration MISSING_IS_NULL = Configuration.defaultConfiguration()
            .addOptions(Option.SUPPRESS_EXCEPTIONS);

    @Autowired
    WebApplicationContext context;

    @Autowired
    WebhookDispatcher dispatcher;

    @Autowired
    WebhookDeliveryRepository repository;

    @Autowired
    WebhookEndpointRepository endpointRepository;

    @Autowired
    WebhookListener listener;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    RestTestClient client;
    TestReceiver receiver;
    Shop shop;

    record Shop(MerchantId id, String apiKey, String secret) {
    }

    @BeforeEach
    void setUp() throws Exception {
        client = RestTestClient.bindToApplicationContext(context).build();
        receiver = new TestReceiver();
        shop = shopWithEndpoint();
    }

    @AfterEach
    void tearDown() {
        client.delete()
                .uri("/v1/webhook-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + shop.apiKey())
                .exchange();
        receiver.close();
    }

    @Test
    void aCapturedPaymentSendsTwoSignedWebhooks() {
        String customer = walletWith(10_000);
        String payment = authorizeJson(shop, customer, 2599);
        String paymentId = text(payment, "$.id");
        Instant beforeCapture = Instant.now();
        capture(paymentId);
        Instant afterCapture = Instant.now();
        awaitDeliveries(2);

        dispatcher.dispatchDue(Instant.now());

        List<TestReceiver.Request> requests = receiver.requests();
        assertThat(requests).hasSize(2);
        for (TestReceiver.Request request : requests) {
            assertThat(request.path()).isEqualTo("/hooks");
            assertThat(request.contentType()).isEqualTo("application/json");
            assertThat(signatureIsValid(request)).isTrue();
        }

        String authorized = bodyWhere(requests, "$.type", "payment.authorized");
        String expectedAuthorized = """
                {
                  "id": "%s",
                  "type": "payment.authorized",
                  "created_at": "%s",
                  "data": {
                    "payment_id": "%s",
                    "customer_account_id": "%s",
                    "amount": {"value": 2599, "currency": "EUR"},
                    "fee": {"value": 61, "currency": "EUR"}
                  }
                }
                """.formatted(text(authorized, "$.id"), text(payment, "$.created_at"), paymentId, customer);
        assertThat(new JsonContent(authorized)).isStrictlyEqualTo(expectedAuthorized);

        // The capture time isn't in the API, so it's checked against the moments around the request.
        String captured = bodyWhere(requests, "$.type", "payment.captured");
        String capturedAt = text(captured, "$.created_at");
        assertThat(Instant.parse(capturedAt)).isBetween(beforeCapture, afterCapture);
        String expectedCaptured = """
                {
                  "id": "%s",
                  "type": "payment.captured",
                  "created_at": "%s",
                  "data": {
                    "payment_id": "%s",
                    "amount": {"value": 2599, "currency": "EUR"},
                    "fee": {"value": 61, "currency": "EUR"},
                    "net": {"value": 2538, "currency": "EUR"}
                  }
                }
                """.formatted(text(captured, "$.id"), capturedAt, paymentId);
        assertThat(new JsonContent(captured)).isStrictlyEqualTo(expectedCaptured);

        List<DeliveryResponse> deliveries = deliveries("");
        assertThat(deliveries).extracting(DeliveryResponse::status).containsOnly(DeliveryStatus.DELIVERED);
        assertThat(deliveries).extracting(DeliveryResponse::attempts).containsOnly(1);
        assertThat(deliveries).extracting(DeliveryResponse::nextAttemptAt).containsOnlyNulls();
        assertThat(deliveries).extracting(DeliveryResponse::lastError).containsOnlyNulls();
        assertThat(deliveries).extracting(DeliveryResponse::deliveredAt).doesNotContainNull();
        // The id in the body is the delivery's id, so receivers can dedupe by it.
        assertThat(deliveries).extracting(delivery -> delivery.id().toString())
                .containsExactlyInAnyOrder(text(authorized, "$.id"), text(captured, "$.id"));
        // The list shows exactly the body that was sent.
        assertThat(deliveries).extracting(delivery -> delivery.event().toString())
                .allSatisfy(
                        event -> assertThat(new JsonContent(event))
                                .isStrictlyEqualTo(event.contains("payment.authorized") ? authorized : captured));

        // The field names merchants see. The typed records above would hide a renamed field.
        String rawList = rawDeliveries(shop, "?limit=1");
        assertThat(new JsonContent(rawList)).extractingPath("$.data[0]")
                .asMap()
                .containsOnlyKeys(
                        "id",
                        "event_type",
                        "status",
                        "attempts",
                        "next_attempt_at",
                        "last_attempt_at",
                        "last_error",
                        "created_at",
                        "delivered_at",
                        "event");
    }

    @Test
    void eventsBeforeTheEndpointExistedAreNotSent() {
        Shop withoutEndpoint = createMerchant();
        String customer = walletWith(10_000);
        String paymentId = authorize(withoutEndpoint, customer, 2599);
        await().atMost(Duration.ofSeconds(5)).until(() -> webhookListenerDone(paymentId) == 1);

        setEndpoint(withoutEndpoint);
        capture(withoutEndpoint, paymentId);

        await().atMost(Duration.ofSeconds(5)).until(() -> webhookListenerDone(paymentId) == 2);
        assertThat(deliveries(withoutEndpoint, "")).extracting(DeliveryResponse::eventType)
                .containsExactly("payment.captured");
        deleteEndpoint(withoutEndpoint);
    }

    @Test
    void aFailedDeliveryIsRetriedWithBackoff() {
        receiver.answer(500, 503);
        authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);

        Instant first = Instant.now();
        dispatcher.dispatchDue(first);

        DeliveryResponse delivery = onlyDelivery();
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(delivery.attempts()).isEqualTo(1);
        assertThat(delivery.lastError()).isEqualTo("HTTP 500");
        Instant next = delivery.nextAttemptAt();
        assertThat(next).isBetween(first.plusSeconds(24).minusMillis(1), first.plusSeconds(36));

        // Not due yet: nothing is sent.
        dispatcher.dispatchDue(next.minusMillis(1));
        assertThat(receiver.requests()).hasSize(1);

        dispatcher.dispatchDue(next);
        delivery = onlyDelivery();
        assertThat(delivery.attempts()).isEqualTo(2);
        assertThat(delivery.lastError()).isEqualTo("HTTP 503");
        Instant afterSecond = delivery.nextAttemptAt();
        assertThat(afterSecond).isBetween(next.plusSeconds(48).minusMillis(1), next.plusSeconds(72));

        dispatcher.dispatchDue(afterSecond);
        delivery = onlyDelivery();
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(delivery.attempts()).isEqualTo(3);
        assertThat(delivery.lastError()).isNull();
        assertThat(receiver.requests()).hasSize(3);
        // Every attempt sends exactly the same body.
        assertThat(receiver.requests()).extracting(TestReceiver.Request::body)
                .containsOnly(receiver.requests().getFirst().body());
    }

    @Test
    void afterTenFailuresADeliveryIsDeadUntilRetriedByHand() {
        receiver.answer(500, 500, 500, 500, 500, 500, 500, 500, 500, 500);
        authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);

        Instant now = Instant.now();
        for (int attempt = 1; attempt <= Backoff.MAX_ATTEMPTS; attempt++) {
            dispatcher.dispatchDue(now);
            // Later than the longest wait, 30 s x 2^8 + 20%.
            now = now.plus(Duration.ofHours(3));
        }

        DeliveryResponse delivery = onlyDelivery();
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.DEAD);
        assertThat(delivery.attempts()).isEqualTo(10);
        assertThat(delivery.nextAttemptAt()).isNull();
        assertThat(delivery.lastError()).isEqualTo("HTTP 500");
        assertThat(deliveries("?status=DEAD")).extracting(DeliveryResponse::id).containsExactly(delivery.id());
        assertThat(deliveries("?status=PENDING")).isEmpty();

        dispatcher.dispatchDue(now.plus(Duration.ofDays(30)));
        assertThat(receiver.requests()).hasSize(10);

        String retriedJson = retry(shop, delivery.id().toString()).expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        DeliveryResponse retried = json.readValue(retriedJson, DeliveryResponse.class);
        assertThat(retried.status()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(retried.attempts()).isZero();

        dispatcher.dispatchDue(Instant.now());
        delivery = onlyDelivery();
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(delivery.attempts()).isEqualTo(1);
        assertThat(receiver.requests()).hasSize(11);
    }

    @Test
    void onlyDeadDeliveriesOfYourOwnCanBeRetried() {
        authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);
        dispatcher.dispatchDue(Instant.now());
        String id = onlyDelivery().id().toString();

        retry(shop, id).expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/delivery-not-dead")
                .jsonPath("$.detail")
                .isEqualTo("delivery %s is DELIVERED, only DEAD deliveries can be retried".formatted(id));

        Shop other = createMerchant();
        retry(other, id).expectStatus().isNotFound().expectBody().jsonPath("$.type").isEqualTo("/problems/not-found");
        retry(shop, UUID.randomUUID().toString()).expectStatus().isNotFound();
        assertThat(deliveries(other, "")).isEmpty();
    }

    @Test
    void aDeadDeliveryIsOnlyRetriedOnceThereIsAnEndpoint() {
        DeliveryResponse dead = deadDelivery();
        String id = dead.id().toString();
        deleteEndpoint(shop);

        expectNoEndpoint(retry(shop, id), id);
        assertThat(onlyDelivery()).isEqualTo(dead);

        // The refused retry must leave nothing behind that a new endpoint would receive.
        shop = setEndpoint(shop);
        dispatcher.dispatchDue(Instant.now().plus(Duration.ofDays(30)));
        assertThat(onlyDelivery()).isEqualTo(dead);
        assertThat(receiver.requests()).hasSize(10);

        retry(shop, id).expectStatus().isOk();
        dispatcher.dispatchDue(Instant.now());
        DeliveryResponse delivered = onlyDelivery();
        assertThat(delivered.status()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(delivered.attempts()).isEqualTo(1);
        assertThat(receiver.requests()).hasSize(11);
    }

    private static void expectNoEndpoint(RestTestClient.ResponseSpec response, String id) {
        String detail = "delivery %s can't be retried, no webhook endpoint is set, create one with PUT /v1/webhook-endpoint"
                .formatted(id);
        response.expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/no-webhook-endpoint")
                .jsonPath("$.title")
                .isEqualTo("No webhook endpoint")
                .jsonPath("$.detail")
                .isEqualTo(detail);
    }

    @Test
    void withoutAnEndpointOtherRetriesFailAsBefore() {
        authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);
        dispatcher.dispatchDue(Instant.now());
        DeliveryResponse delivered = onlyDelivery();
        deleteEndpoint(shop);

        retry(shop, delivered.id().toString()).expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/delivery-not-dead");
        retry(shop, UUID.randomUUID().toString()).expectStatus()
                .isNotFound()
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/not-found");
        assertThat(onlyDelivery()).isEqualTo(delivered);
    }

    // The delete has happened but isn't committed yet. The retry must wait for it, not trust the endpoint it still sees.
    @Test
    void aRetryDuringADeleteWaitsAndIsRefused() throws Exception {
        DeliveryResponse dead = deadDelivery();
        String id = dead.id().toString();

        try (ExecutorService threads = Executors.newSingleThreadExecutor()) {
            Future<RestTestClient.ResponseSpec> response = transaction.execute(status -> {
                endpointRepository.delete(shop.id());
                repository.cancelPending(shop.id());
                Future<RestTestClient.ResponseSpec> retry = threads.submit(() -> retry(shop, id));
                awaitBlockedQuery("%webhook_endpoints%FOR KEY SHARE%");
                return retry;
            });
            expectNoEndpoint(response.get(), id);
        }

        assertThat(onlyDelivery()).isEqualTo(dead);
    }

    // The other order: the retry holds the lock, so the delete waits and then cancels what the retry put back.
    @Test
    void aDeleteDuringARetryWaitsAndCancelsIt() throws Exception {
        UUID id = deadDelivery().id();

        try (ExecutorService threads = Executors.newSingleThreadExecutor()) {
            Future<?> delete = transaction.execute(status -> {
                assertThat(endpointRepository.lock(shop.id())).isTrue();
                Future<?> running = threads.submit(() -> deleteEndpoint(shop));
                awaitBlockedQuery("DELETE FROM webhook_endpoints%");
                assertThat(repository.retryDead(shop.id(), id, Instant.now())).isTrue();
                return running;
            });
            delete.get();
        }

        assertThat(onlyDelivery().status()).isEqualTo(DeliveryStatus.CANCELLED);
        dispatcher.dispatchDue(Instant.now().plus(Duration.ofDays(1)));
        assertThat(receiver.requests()).hasSize(10);
    }

    /** Waits until PostgreSQL reports a query like this one waiting for a lock. */
    private void awaitBlockedQuery(String pattern) {
        // On its own connection (another thread), because pg_stat_activity is frozen within a transaction.
        String sql = "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE :pattern";
        await().atMost(Duration.ofSeconds(5))
                .until(() -> jdbc.sql(sql).param("pattern", pattern).query(Long.class).single() == 1);
    }

    /** A delivery that failed 10 times. The receiver answers 200 again afterwards. */
    private DeliveryResponse deadDelivery() {
        receiver.answer(500, 500, 500, 500, 500, 500, 500, 500, 500, 500);
        authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);
        Instant now = Instant.now();
        for (int attempt = 1; attempt <= Backoff.MAX_ATTEMPTS; attempt++) {
            dispatcher.dispatchDue(now);
            now = now.plus(Duration.ofHours(3));
        }
        DeliveryResponse delivery = onlyDelivery();
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.DEAD);
        return delivery;
    }

    @Test
    void removingTheEndpointCancelsWhatWasNotSent() {
        String customer = walletWith(10_000);
        String paymentId = authorize(customer, 2599);
        awaitDeliveries(1);
        dispatcher.dispatchDue(Instant.now());
        receiver.answer(500);
        capture(paymentId);
        awaitDeliveries(2);
        dispatcher.dispatchDue(Instant.now());

        deleteEndpoint(shop);

        List<DeliveryResponse> deliveries = deliveries("");
        Map<String, DeliveryStatus> statusByType = deliveries.stream()
                .collect(toMap(DeliveryResponse::eventType, DeliveryResponse::status));
        assertThat(statusByType).isEqualTo(
                Map.of("payment.authorized", DeliveryStatus.DELIVERED, "payment.captured", DeliveryStatus.CANCELLED));
        assertThat(deliveries).extracting(DeliveryResponse::nextAttemptAt).containsOnlyNulls();
        dispatcher.dispatchDue(Instant.now().plus(Duration.ofDays(1)));
        assertThat(receiver.requests()).hasSize(2);
    }

    @Test
    void eachRefundIsItsOwnWebhook() {
        String paymentId = authorize(walletWith(10_000), 2000);
        capture(paymentId);
        String firstRefund = refund(paymentId, 500);
        String secondRefund = refund(paymentId, 700);
        awaitDeliveries(4);

        dispatcher.dispatchDue(Instant.now());

        List<TestReceiver.Request> requests = receiver.requests();
        assertThat(requests).hasSize(4);
        expectRefundWebhook(requests, paymentId, firstRefund, 500, 500);
        expectRefundWebhook(requests, paymentId, secondRefund, 700, 1200);
    }

    private static void expectRefundWebhook(
            List<TestReceiver.Request> requests,
            String paymentId,
            String refund,
            long amount,
            long totalRefunded) {
        String refundId = text(refund, "$.id");
        String body = bodyWhere(requests, "$.data.refund_id", refundId);
        String expected = """
                {
                  "id": "%s",
                  "type": "payment.refunded",
                  "created_at": "%s",
                  "data": {
                    "payment_id": "%s",
                    "refund_id": "%s",
                    "amount": {"value": %d, "currency": "EUR"},
                    "total_refunded": {"value": %d, "currency": "EUR"}
                  }
                }
                """.formatted(
                text(body, "$.id"),
                text(refund, "$.created_at"),
                paymentId,
                refundId,
                amount,
                totalRefunded);
        assertThat(new JsonContent(body)).isStrictlyEqualTo(expected);
    }

    // Spring Modulith may hand an event to the listener again, e.g. after a crash. The unique key keeps one delivery.
    // The bean is a proxy that runs the method later on another thread, so the test calls the object behind it.
    @Test
    void anEventHandledTwiceGivesOneDelivery() {
        WebhookListener target = AopTestUtils.getTargetObject(listener);
        var event = new PaymentEvent.Voided(
                new PaymentId(UUID.randomUUID()),
                shop.id(),
                Money.of(2599, EUR),
                Instant.parse("2026-12-06T10:00:00Z"));

        target.on(event);
        target.on(event);

        assertThat(deliveries("")).extracting(DeliveryResponse::eventType).containsExactly("payment.voided");
    }

    @Test
    void aClaimedDeliveryIsHiddenUntilItsLeaseEnds() {
        authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);
        UUID id = onlyDelivery().id();
        Instant now = Instant.now();

        List<UUID> first = claimedIds(now);
        List<UUID> whileLeased = claimedIds(now.plusSeconds(29));
        List<UUID> afterLease = claimedIds(now.plus(WebhookDispatcher.LEASE));

        assertThat(first).contains(id);
        assertThat(whileLeased).doesNotContain(id);
        assertThat(afterLease).contains(id);
    }

    // The first attempt hung past its lease, so a second one claimed the delivery. Only the first result recorded counts.
    @Test
    void aLateResultCannotOverwriteANewerOne() {
        authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);
        UUID id = onlyDelivery().id();
        Instant now = Instant.now();
        ClaimedDelivery firstClaim = claimed(id, now);
        ClaimedDelivery secondClaim = claimed(id, now.plus(WebhookDispatcher.LEASE));

        repository.recordFailed(secondClaim, now, "HTTP 500", Optional.of(now.plusSeconds(30)));
        repository.recordDelivered(firstClaim, now);

        DeliveryResponse delivery = onlyDelivery();
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(delivery.attempts()).isEqualTo(1);
        assertThat(delivery.lastError()).isEqualTo("HTTP 500");
    }

    @Test
    void aFullBatchMeansThereMayBeMore() {
        insertDue(shop.id(), 60);

        int first = dispatcher.dispatchDue(Instant.now());
        int second = dispatcher.dispatchDue(Instant.now());

        assertThat(first).isEqualTo(WebhookDispatcher.BATCH_SIZE);
        assertThat(second).isEqualTo(10);
        assertThat(receiver.requests()).hasSize(60);
    }

    // Deliveries written while the endpoint was being removed have no endpoint. They are older than anything else, so
    // if the claim picked them first they would fill every batch and nothing would be sent.
    @Test
    void deliveriesWithoutAnEndpointNeverBlockOthers() {
        var orphanMerchant = new MerchantId(UUID.randomUUID());
        insertDue(orphanMerchant, WebhookDispatcher.BATCH_SIZE + 10);
        try {
            authorize(walletWith(10_000), 2599);
            awaitDeliveries(1);

            dispatcher.dispatchDue(Instant.now());

            assertThat(onlyDelivery().status()).isEqualTo(DeliveryStatus.DELIVERED);
            String sql = """
                    SELECT count(*) FROM webhook_deliveries
                    WHERE merchant_id = :merchantId AND status = 'PENDING' AND next_attempt_at = :due
                    """;
            long untouched = jdbc.sql(sql)
                    .param("merchantId", orphanMerchant.value())
                    .param("due", LONG_AGO.atOffset(ZoneOffset.UTC))
                    .query(Long.class)
                    .single();
            assertThat(untouched).isEqualTo(WebhookDispatcher.BATCH_SIZE + 10);
        } finally {
            String sql = "DELETE FROM webhook_deliveries WHERE merchant_id = :merchantId";
            jdbc.sql(sql).param("merchantId", orphanMerchant.value()).update();
        }
    }

    /** Writes pending deliveries that have been due for a long time, so they come before everything else. */
    private void insertDue(MerchantId merchantId, int count) {
        String sql = """
                INSERT INTO webhook_deliveries
                    (id, merchant_id, event_key, event_type, payload, status, next_attempt_at, created_at)
                SELECT gen_random_uuid(), :merchantId, 'test:' || gen_random_uuid(), 'payment.voided', '{}', 'PENDING',
                       :due, :due
                FROM generate_series(1, :count)
                """;
        jdbc.sql(sql)
                .param("merchantId", merchantId.value())
                .param("due", LONG_AGO.atOffset(ZoneOffset.UTC))
                .param("count", count)
                .update();
    }

    @RepeatedTest(3)
    void dispatchersRunningAtOnceSendEachDeliveryOnce() throws Exception {
        String customer = walletWith(100_000);
        for (int i = 0; i < 20; i++) {
            authorize(customer, 1000);
        }
        awaitDeliveries(20);
        Instant now = Instant.now();

        var start = new CountDownLatch(1);
        List<Callable<Integer>> dispatchers = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            dispatchers.add(() -> {
                start.await();
                return dispatcher.dispatchDue(now);
            });
        }
        try (ExecutorService threads = Executors.newFixedThreadPool(4)) {
            List<Future<Integer>> results = dispatchers.stream().map(threads::submit).toList();
            start.countDown();
            for (Future<Integer> result : results) {
                result.get();
            }
        }

        List<String> sentIds = receiver.requests().stream().map(request -> text(request.body(), "$.id")).toList();
        assertThat(sentIds).hasSize(20).doesNotHaveDuplicates();
        List<DeliveryResponse> deliveries = deliveries("?limit=100");
        assertThat(deliveries).hasSize(20).extracting(DeliveryResponse::status).containsOnly(DeliveryStatus.DELIVERED);
        assertThat(deliveries).extracting(DeliveryResponse::attempts).containsOnly(1);
    }

    @Test
    void theListIsNewestFirstAndCanBeFilteredAndLimited() {
        String paymentId = authorize(walletWith(10_000), 2599);
        awaitDeliveries(1);
        capture(paymentId);
        awaitDeliveries(2);

        assertThat(deliveries("")).extracting(DeliveryResponse::eventType)
                .containsExactly("payment.captured", "payment.authorized");
        assertThat(deliveries("?limit=1")).extracting(DeliveryResponse::eventType).containsExactly("payment.captured");
        assertThat(deliveries("?status=DELIVERED")).isEmpty();
        assertThat(deliveries("?status=PENDING")).hasSize(2);
    }

    @Test
    void badListParametersAre400AndEverythingNeedsAnApiKey() {
        get("?limit=0", shop.apiKey()).expectStatus().isBadRequest();
        get("?limit=101", shop.apiKey()).expectStatus().isBadRequest();
        get("?status=LOST", shop.apiKey()).expectStatus().isBadRequest();
        get("", "sk_test_unknown").expectStatus().isUnauthorized();
        retry(new Shop(shop.id(), "sk_test_unknown", ""), UUID.randomUUID().toString()).expectStatus().isUnauthorized();
    }

    private boolean signatureIsValid(TestReceiver.Request request) {
        String header = request.signature();
        long timestamp = Long.parseLong(header.substring(2, header.indexOf(',')));
        return header.equals(WebhookSignature.header(shop.secret(), timestamp, request.body()));
    }

    /** The one received body whose value at {@code path} is {@code value}. Bodies without the path don't match. */
    private static String bodyWhere(List<TestReceiver.Request> requests, String path, String value) {
        List<String> matches = requests.stream()
                .map(TestReceiver.Request::body)
                .filter(body -> value.equals(JsonPath.using(MISSING_IS_NULL).parse(body).read(path, String.class)))
                .toList();
        assertThat(matches).hasSize(1);
        return matches.getFirst();
    }

    /** A text value from JSON. JsonPath converts it to the class given, so no cast is needed. */
    private static String text(String json, String path) {
        return JsonPath.parse(json).read(path, String.class);
    }

    private List<UUID> claimedIds(Instant now) {
        return repository.claimDue(now, now.plus(WebhookDispatcher.LEASE), 50)
                .stream()
                .map(ClaimedDelivery::id)
                .toList();
    }

    private ClaimedDelivery claimed(UUID id, Instant now) {
        return repository.claimDue(now, now.plus(WebhookDispatcher.LEASE), 50)
                .stream()
                .filter(delivery -> delivery.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    /** Waits until the webhooks listener has handled the payment's events. It runs after the commit, on its own. */
    private long webhookListenerDone(String paymentId) {
        String sql = """
                SELECT count(*)
                FROM event_publication
                WHERE listener_id LIKE '%WebhookListener%'
                  AND serialized_event LIKE :pattern
                  AND completion_date IS NOT NULL
                """;
        return jdbc.sql(sql).param("pattern", "%" + paymentId + "%").query(Long.class).single();
    }

    private void awaitDeliveries(int count) {
        await().atMost(Duration.ofSeconds(5)).until(() -> deliveries("?limit=100").size() == count);
    }

    private DeliveryResponse onlyDelivery() {
        List<DeliveryResponse> deliveries = deliveries("");
        assertThat(deliveries).hasSize(1);
        return deliveries.getFirst();
    }

    private List<DeliveryResponse> deliveries(String query) {
        return deliveries(shop, query);
    }

    /**
     * The merchant's deliveries, read into the controller's own response records. Read with the app's
     * {@link JsonMapper}, because the test client's own mapper doesn't know the API uses snake_case.
     */
    private List<DeliveryResponse> deliveries(Shop merchant, String query) {
        return json.readValue(rawDeliveries(merchant, query), DeliveryListResponse.class).data();
    }

    private String rawDeliveries(Shop merchant, String query) {
        return get(query, merchant.apiKey()).expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }

    private RestTestClient.ResponseSpec get(String query, String apiKey) {
        return client.get()
                .uri("/v1/webhook-deliveries" + query)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .exchange();
    }

    private RestTestClient.ResponseSpec retry(Shop merchant, String id) {
        return client.post()
                .uri("/v1/webhook-deliveries/{id}/retry", id)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + merchant.apiKey())
                .exchange();
    }

    private Shop shopWithEndpoint() {
        return setEndpoint(createMerchant());
    }

    private Shop setEndpoint(Shop merchant) {
        String body = """
                {"url": "%s"}
                """.formatted(receiver.url("/hooks"));
        String json = client.put()
                .uri("/v1/webhook-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + merchant.apiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        return new Shop(merchant.id(), merchant.apiKey(), text(json, "$.secret"));
    }

    private void deleteEndpoint(Shop merchant) {
        client.delete()
                .uri("/v1/webhook-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + merchant.apiKey())
                .exchange()
                .expectStatus()
                .isNoContent();
    }

    private Shop createMerchant() {
        String body = """
                {"name": "Coffee Shop", "currency": "EUR", "fee_basis_points": 140, "fee_fixed": 25}
                """;
        String json = post("/v1/merchants", null, null, body);
        var id = new MerchantId(UUID.fromString(text(json, "$.id")));
        return new Shop(id, text(json, "$.api_key"), null);
    }

    private String walletWith(long cents) {
        String account = """
                {"type": "CUSTOMER_WALLET", "currency": "EUR", "owner_id": "%s"}
                """.formatted(UUID.randomUUID());
        String id = text(post("/v1/accounts", null, null, account), "$.id");
        String deposit = """
                {"account_id": "%s", "amount": {"value": %d, "currency": "EUR"}}
                """.formatted(id, cents);
        post("/v1/deposits", null, UUID.randomUUID().toString(), deposit);
        return id;
    }

    /** @return the payment's ID */
    private String authorize(String customer, long cents) {
        return authorize(shop, customer, cents);
    }

    /** @return the payment's ID */
    private String authorize(Shop merchant, String customer, long cents) {
        return text(authorizeJson(merchant, customer, cents), "$.id");
    }

    /** @return the authorized payment as JSON */
    private String authorizeJson(Shop merchant, String customer, long cents) {
        String body = """
                {"customer_account_id": "%s", "amount": {"value": %d, "currency": "EUR"}}
                """.formatted(customer, cents);
        String json = post("/v1/payments", merchant.apiKey(), UUID.randomUUID().toString(), body);
        assertThat(text(json, "$.status")).isEqualTo("AUTHORIZED");
        return json;
    }

    private void capture(String paymentId) {
        capture(shop, paymentId);
    }

    private void capture(Shop merchant, String paymentId) {
        String uri = "/v1/payments/%s/capture".formatted(paymentId);
        client.post()
                .uri(uri)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + merchant.apiKey())
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .exchange()
                .expectStatus()
                .isOk();
    }

    /** @return the refund as JSON */
    private String refund(String paymentId, long cents) {
        String body = """
                {"amount": {"value": %d, "currency": "EUR"}}
                """.formatted(cents);
        String uri = "/v1/payments/%s/refunds".formatted(paymentId);
        return post(uri, shop.apiKey(), UUID.randomUUID().toString(), body);
    }

    /** POSTs and expects 201 Created. */
    private String post(String uri, String apiKey, String idempotencyKey, String body) {
        RestTestClient.RequestBodySpec request = client.post().uri(uri).contentType(MediaType.APPLICATION_JSON);
        if (apiKey != null) {
            request = request.header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey);
        }
        if (idempotencyKey != null) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }
        return request.body(body)
                .exchange()
                .expectStatus()
                .isCreated()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }
}
