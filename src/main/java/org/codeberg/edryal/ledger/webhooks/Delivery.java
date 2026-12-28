package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** One webhook and its attempts, as the merchant sees it. */
record Delivery(
        UUID id,
        String eventType,
        String payload,
        DeliveryStatus status,
        int attempts,
        Optional<Instant> nextAttemptAt,
        Optional<Instant> lastAttemptAt,
        Optional<String> lastError,
        Instant createdAt,
        Optional<Instant> deliveredAt) {
}
