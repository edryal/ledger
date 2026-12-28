package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.merchants.Merchant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/v1/webhook-deliveries")
class WebhookDeliveryController {

    private final WebhookDeliveries deliveries;
    private final JsonMapper json;

    WebhookDeliveryController(WebhookDeliveries deliveries, JsonMapper json) {
        this.deliveries = deliveries;
        this.json = json;
    }

    /** @param event the body that was sent, as JSON */
    record DeliveryResponse(
            UUID id,
            String eventType,
            DeliveryStatus status,
            int attempts,
            Instant nextAttemptAt,
            Instant lastAttemptAt,
            String lastError,
            Instant createdAt,
            Instant deliveredAt,
            JsonNode event) {
    }

    record DeliveryListResponse(List<DeliveryResponse> data) {
    }

    /** The merchant's deliveries, newest first. */
    @GetMapping
    DeliveryListResponse list(
            Merchant merchant,
            @RequestParam Optional<DeliveryStatus> status,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        List<DeliveryResponse> data = deliveries.list(merchant.id(), status, limit)
                .stream()
                .map(this::toResponse)
                .toList();
        return new DeliveryListResponse(data);
    }

    /** Sends a {@code DEAD} delivery again, with a new set of attempts. */
    @PostMapping("/{id}/retry")
    DeliveryResponse retry(Merchant merchant, @PathVariable UUID id) {
        return toResponse(deliveries.retry(merchant.id(), id));
    }

    private DeliveryResponse toResponse(Delivery delivery) {
        return new DeliveryResponse(
                delivery.id(),
                delivery.eventType(),
                delivery.status(),
                delivery.attempts(),
                delivery.nextAttemptAt().orElse(null),
                delivery.lastAttemptAt().orElse(null),
                delivery.lastError().orElse(null),
                delivery.createdAt(),
                delivery.deliveredAt().orElse(null),
                json.readTree(delivery.payload()));
    }
}
