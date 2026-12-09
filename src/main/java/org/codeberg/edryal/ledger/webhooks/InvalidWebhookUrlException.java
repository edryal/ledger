package org.codeberg.edryal.ledger.webhooks;

/** Thrown when a webhook URL is malformed or points somewhere the app must not call. */
class InvalidWebhookUrlException extends RuntimeException {

    InvalidWebhookUrlException(String reason) {
        super(reason);
    }
}
