package org.codeberg.edryal.ledger.webhooks;

/** Thrown when a merchant asks for its webhook endpoint but hasn't set one. */
class WebhookEndpointNotFoundException extends RuntimeException {

    WebhookEndpointNotFoundException() {
        super("no webhook endpoint is set, create one with PUT /v1/webhook-endpoint");
    }
}
