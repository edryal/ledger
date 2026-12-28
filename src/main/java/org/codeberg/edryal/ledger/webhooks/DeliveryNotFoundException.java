package org.codeberg.edryal.ledger.webhooks;

import java.util.UUID;

/** Thrown when a delivery doesn't exist or belongs to another merchant. */
class DeliveryNotFoundException extends RuntimeException {

    DeliveryNotFoundException(UUID id) {
        super("delivery not found: " + id);
    }
}
