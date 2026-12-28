package org.codeberg.edryal.ledger.demo;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.codeberg.edryal.ledger.common.Money;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends many {@code POST /v1/payments} requests at the same moment, over real HTTP to this app, and reports what each
 * one got back. A browser opens only about 6 connections per site, so it can't do this itself.
 *
 * <p>Each request runs on its own virtual thread and waits at a latch until all of them are ready, so they reach the
 * server together.
 */
@Component
@Profile("demo")
class PaymentBurst {

    private final LocalApi api;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    PaymentBurst(LocalApi api, JsonMapper json) {
        this.api = api;
        this.json = json;
    }

    /**
     * What one request got back. Times are microseconds since the burst started, many are answered in the same
     * millisecond.
     */
    record Result(
            int index,
            int httpStatus,
            UUID paymentId,
            String paymentStatus,
            boolean replayed,
            long startedMicros,
            long finishedMicros) {
    }

    record Outcome(List<Result> results, long elapsedMillis) {
    }

    /**
     * @param description        what each payment is for
     * @param sameIdempotencyKey true sends every request with one key, like a client retrying, false gives each
     *                           request its own key, like separate purchases
     */
    Outcome run(
            String apiKey,
            UUID customerAccountId,
            Money amount,
            String description,
            int count,
            boolean sameIdempotencyKey) throws Exception {
        String body = paymentBody(customerAccountId, amount, description);
        String sharedKey = UUID.randomUUID().toString();
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch go = new CountDownLatch(1);
        long start = System.nanoTime();

        List<Future<Result>> futures = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < count; i++) {
                int index = i;
                String key = sameIdempotencyKey ? sharedKey : UUID.randomUUID().toString();
                HttpRequest request = paymentRequest(apiKey, key, body);
                futures.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    return send(index, request, start);
                }));
            }
            ready.await();
            go.countDown();
        }

        List<Result> results = new ArrayList<>();
        for (Future<Result> future : futures) {
            results.add(future.get());
        }
        return new Outcome(results, microsSince(start) / 1000);
    }

    private Result send(int index, HttpRequest request, long start) throws Exception {
        long started = microsSince(start);
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        long finished = microsSince(start);

        boolean replayed = response.headers().firstValue("Idempotent-Replayed").isPresent();
        if (response.statusCode() != 201) {
            return new Result(index, response.statusCode(), null, null, replayed, started, finished);
        }
        JsonNode payment = json.readTree(response.body());
        UUID paymentId = UUID.fromString(payment.get("id").asString());
        String status = payment.get("status").asString();
        return new Result(index, response.statusCode(), paymentId, status, replayed, started, finished);
    }

    private HttpRequest paymentRequest(String apiKey, String idempotencyKey, String body) {
        return HttpRequest.newBuilder(URI.create(api.baseUrl() + "/v1/payments"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .header("Idempotency-Key", idempotencyKey)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private String paymentBody(UUID customerAccountId, Money amount, String description) {
        var moneyJson = Map.of("value", amount.minorUnits(), "currency", amount.currency().getCurrencyCode());
        var bodyJson = Map.of(
                "customer_account_id",
                customerAccountId.toString(),
                "amount",
                moneyJson,
                "description",
                description);
        return json.writeValueAsString(bodyJson);
    }

    private static long microsSince(long start) {
        return (System.nanoTime() - start) / 1000;
    }
}
