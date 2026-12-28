package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What merchants can do with their deliveries: list them and retry dead ones. */
@Service
@Transactional
class WebhookDeliveries {

    private final WebhookDeliveryRepository deliveries;
    private final WebhookEndpointRepository endpoints;

    WebhookDeliveries(WebhookDeliveryRepository deliveries, WebhookEndpointRepository endpoints) {
        this.deliveries = deliveries;
        this.endpoints = endpoints;
    }

    @Transactional(readOnly = true)
    List<Delivery> list(MerchantId merchantId, Optional<DeliveryStatus> status, int limit) {
        return deliveries.findByMerchant(merchantId, status, limit);
    }

    /**
     * Puts a dead delivery back in the queue. It goes to the endpoint the merchant has now.
     *
     * <p>Without an endpoint it would stay {@code PENDING}, and be sent by surprise once a new one is set. The endpoint
     * is locked first, so it can't be removed between the check and the update.
     *
     * @throws DeliveryNotFoundException  if the merchant has no such delivery
     * @throws DeliveryNotDeadException   if it isn't {@code DEAD}
     * @throws NoWebhookEndpointException if it's {@code DEAD} but the merchant has no endpoint
     */
    Delivery retry(MerchantId merchantId, UUID id) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        boolean hasEndpoint = endpoints.lock(merchantId);
        if (hasEndpoint && deliveries.retryDead(merchantId, id, now)) {
            return deliveries.find(merchantId, id).orElseThrow();
        }

        Delivery delivery = deliveries.find(merchantId, id).orElseThrow(() -> new DeliveryNotFoundException(id));
        if (!hasEndpoint && delivery.status() == DeliveryStatus.DEAD) {
            throw new NoWebhookEndpointException(id);
        }
        throw new DeliveryNotDeadException(id, delivery.status());
    }
}
