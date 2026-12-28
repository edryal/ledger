package org.codeberg.edryal.ledger.webhooks;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sends one webhook. Never follows redirects, because a redirect could point to an address the URL policy refuses.
 * Only the response status matters, the body is thrown away.
 */
@Component
class WebhookSender {

    private final WebhookUrlPolicy urlPolicy;
    private final Duration timeout;
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** @param timeout for the whole attempt, from connecting to the last byte of the answer */
    WebhookSender(WebhookUrlPolicy urlPolicy, @Value("${ledger.webhooks.request-timeout:PT10S}") Duration timeout) {
        this.urlPolicy = urlPolicy;
        this.timeout = timeout;
    }

    /** @return empty if the receiver answered with 2xx, otherwise what went wrong */
    Optional<String> send(ClaimedDelivery delivery, Instant now) {
        try {
            // Resolved again before every attempt, because the host's address can change after it was registered.
            urlPolicy.checkHost(delivery.url());
        } catch (InvalidWebhookUrlException e) {
            return Optional.of(e.getMessage());
        }

        String signature = WebhookSignature.header(delivery.secret(), now.getEpochSecond(), delivery.payload());
        HttpRequest request = HttpRequest.newBuilder(delivery.url())
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("User-Agent", "ledger-webhooks")
                .header(WebhookSignature.HEADER, signature)
                .POST(HttpRequest.BodyPublishers.ofString(delivery.payload()))
                .build();

        // The request timeout above only covers waiting for the status line. A receiver could then send its body
        // forever, so the whole exchange gets the same limit here, and is cancelled when it runs out.
        CompletableFuture<HttpResponse<Void>> response = http
                .sendAsync(request, HttpResponse.BodyHandlers.discarding());
        try {
            int status = response.get(timeout.toMillis(), TimeUnit.MILLISECONDS).statusCode();
            return status >= 200 && status < 300 ? Optional.empty() : Optional.of("HTTP " + status);
        } catch (TimeoutException e) {
            response.cancel(true);
            return Optional.of("timed out");
        } catch (ExecutionException e) {
            return Optional.of(describe(e.getCause()));
        } catch (InterruptedException e) {
            response.cancel(true);
            Thread.currentThread().interrupt();
            return Optional.of("interrupted");
        }
    }

    private static String describe(Throwable failure) {
        if (failure instanceof HttpTimeoutException) {
            return "timed out";
        }
        if (failure instanceof IOException) {
            return "could not connect: " + failure.getClass().getSimpleName();
        }
        return "failed: " + failure.getClass().getSimpleName();
    }
}
