package org.codeberg.edryal.ledger.webhooks;

import java.util.UUID;

/** Thrown when a dead delivery is retried by hand but the merchant has no endpoint to send it to. */
class NoWebhookEndpointException extends RuntimeException {

    NoWebhookEndpointException(UUID id) {
        super(
                "delivery %s can't be retried, no webhook endpoint is set, create one with PUT /v1/webhook-endpoint"
                        .formatted(id));
    }
}
