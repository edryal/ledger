package org.codeberg.edryal.ledger.webhooks;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A merchant's webhook receiver for tests: a real HTTP server on a free localhost port. Records every request and
 * answers with the statuses it's told to, then 200.
 */
class TestReceiver implements AutoCloseable {

    record Request(String path, String contentType, String userAgent, String signature, String body) {
    }

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();
    private volatile Duration delay = Duration.ZERO;
    private volatile Duration bodyDelay = Duration.ZERO;

    TestReceiver() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange; InputStream body = exchange.getRequestBody()) {
            String text = new String(body.readAllBytes(), StandardCharsets.UTF_8);
            requests.add(
                    new Request(
                            exchange.getRequestURI().getPath(),
                            exchange.getRequestHeaders().getFirst("Content-Type"),
                            exchange.getRequestHeaders().getFirst("User-Agent"),
                            exchange.getRequestHeaders().getFirst(WebhookSignature.HEADER),
                            text));
            Thread.sleep(delay);
            Integer status = statuses.poll();
            int answer = status == null ? 200 : status;
            if (answer == 302) {
                exchange.getResponseHeaders().add("Location", url("/redirected").toString());
            }
            if (bodyDelay.isZero()) {
                exchange.sendResponseHeaders(answer, -1);
                return;
            }
            // Headers right away, then a body that takes its time: 0 means chunked, length unknown.
            exchange.sendResponseHeaders(answer, 0);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            Thread.sleep(bodyDelay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The next requests get these statuses, in order. Later ones get 200. */
    TestReceiver answer(Integer... statuses) {
        this.statuses.addAll(List.of(statuses));
        return this;
    }

    /** Waits this long before answering. */
    TestReceiver delay(Duration delay) {
        this.delay = delay;
        return this;
    }

    /** Sends the status and headers right away, but takes this long to finish the body. */
    TestReceiver slowBody(Duration bodyDelay) {
        this.bodyDelay = bodyDelay;
        return this;
    }

    URI url(String path) {
        return URI.create("http://127.0.0.1:%d%s".formatted(server.getAddress().getPort(), path));
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
