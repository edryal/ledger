package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.codeberg.edryal.ledger.payments.PaymentEvent;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

/**
 * Turns payment events into pending deliveries. It only writes a row, the {@link WebhookDispatcher} sends it later,
 * so no network call happens inside a transaction.
 *
 * <p>Runs after the payment's transaction committed, in its own transaction. Spring Modulith marks the event as
 * handled in that same transaction, so the row and the mark are saved together. If this fails, the event stays
 * unhandled in {@code event_publication} and is handled again on restart. Each event has a unique key, so handling it
 * twice still gives one delivery.
 */
@Component
class WebhookListener {

    private final WebhookEndpointRepository endpoints;
    private final WebhookDeliveryRepository deliveries;
    private final JsonMapper json;

    WebhookListener(WebhookEndpointRepository endpoints, WebhookDeliveryRepository deliveries, JsonMapper json) {
        this.endpoints = endpoints;
        this.deliveries = deliveries;
        this.json = json;
    }

    record Payload(UUID id, String type, Instant createdAt, Object data) {
    }

    @ApplicationModuleListener
    void on(PaymentEvent paymentEvent) {
        WebhookEvent event = WebhookEvent.from(paymentEvent);
        if (endpoints.find(event.merchantId()).isEmpty()) {
            return;
        }

        UUID id = UUID.randomUUID();
        String payload = json.writeValueAsString(new Payload(id, event.type(), event.occurredAt(), event.data()));
        deliveries.insertIfNew(id, event, payload, Instant.now().truncatedTo(ChronoUnit.MICROS));
    }
}
