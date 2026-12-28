package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Sends to a real HTTP server on localhost. No Spring, no database. */
class WebhookSenderTest {

    private static final String SECRET = "whsec_test_secret";
    private static final String PAYLOAD = "{\"id\":\"abc\",\"type\":\"payment.captured\"}";
    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

    private final WebhookSender sender = new WebhookSender(new WebhookUrlPolicy(true), Duration.ofSeconds(1));
    private TestReceiver receiver;

    @BeforeEach
    void startReceiver() throws Exception {
        receiver = new TestReceiver();
    }

    @AfterEach
    void stopReceiver() {
        receiver.close();
    }

    @Test
    void postsTheSignedPayload() {
        Optional<String> error = sender.send(delivery(receiver.url("/hooks")), NOW);

        assertThat(error).isEmpty();
        assertThat(receiver.requests()).containsExactly(
                new TestReceiver.Request(
                        "/hooks",
                        "application/json",
                        "ledger-webhooks",
                        WebhookSignature.header(SECRET, NOW.getEpochSecond(), PAYLOAD),
                        PAYLOAD));
    }

    @ParameterizedTest
    @ValueSource(ints = { 200, 201, 202, 204, 299 })
    void every2xxIsASuccess(int status) {
        receiver.answer(status);

        assertThat(sender.send(delivery(receiver.url("/hooks")), NOW)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = { 301, 400, 401, 404, 410, 500, 502, 503 })
    void anyOtherStatusIsAFailure(int status) {
        receiver.answer(status);

        assertThat(sender.send(delivery(receiver.url("/hooks")), NOW)).contains("HTTP " + status);
    }

    @Test
    void redirectsAreNotFollowed() {
        receiver.answer(302);

        assertThat(sender.send(delivery(receiver.url("/hooks")), NOW)).contains("HTTP 302");
        assertThat(receiver.requests()).extracting(TestReceiver.Request::path).containsExactly("/hooks");
    }

    @Test
    void aSlowReceiverTimesOut() {
        receiver.delay(Duration.ofSeconds(3));

        assertThat(sender.send(delivery(receiver.url("/hooks")), NOW)).contains("timed out");
    }

    // The answer starts in time but its body never ends. The whole attempt must still stop at the timeout.
    @Test
    void aReceiverThatNeverFinishesItsBodyTimesOut() {
        receiver.slowBody(Duration.ofSeconds(30));
        long start = System.nanoTime();

        Optional<String> error = sender.send(delivery(receiver.url("/hooks")), NOW);

        assertThat(error).contains("timed out");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aClosedPortIsAFailure() throws Exception {
        int closedPort;
        try (var socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        Optional<String> error = sender.send(delivery(URI.create("http://127.0.0.1:" + closedPort + "/")), NOW);

        assertThat(error).contains("could not connect: ConnectException");
    }

    // The URL was allowed when registered, but now points to a private address. Checked again before every send.
    @Test
    void aPrivateAddressIsRefusedBeforeConnecting() {
        var strict = new WebhookSender(new WebhookUrlPolicy(false), Duration.ofSeconds(1));

        Optional<String> error = strict.send(delivery(receiver.url("/hooks")), NOW);

        assertThat(error).contains("the host 127.0.0.1 resolves to 127.0.0.1, which is not a public address");
        assertThat(receiver.requests()).isEmpty();
    }

    private static ClaimedDelivery delivery(URI url) {
        return new ClaimedDelivery(UUID.randomUUID(), PAYLOAD, 0, url, SECRET);
    }
}
