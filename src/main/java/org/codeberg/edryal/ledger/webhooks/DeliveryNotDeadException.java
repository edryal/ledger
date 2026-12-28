package org.codeberg.edryal.ledger.webhooks;

import java.util.UUID;

/** Thrown when a delivery is retried by hand but isn't {@code DEAD}. */
class DeliveryNotDeadException extends RuntimeException {

    DeliveryNotDeadException(UUID id, DeliveryStatus status) {
        super("delivery %s is %s, only DEAD deliveries can be retried".formatted(id, status));
    }
}
