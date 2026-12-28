package org.codeberg.edryal.ledger.webhooks;

import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Sets, reads and removes a merchant's webhook endpoint. */
@Service
@Transactional
class WebhookEndpoints {

    private final WebhookEndpointRepository endpoints;
    private final WebhookDeliveryRepository deliveries;
    private final WebhookUrlPolicy urlPolicy;

    WebhookEndpoints(
            WebhookEndpointRepository endpoints,
            WebhookDeliveryRepository deliveries,
            WebhookUrlPolicy urlPolicy) {
        this.endpoints = endpoints;
        this.deliveries = deliveries;
        this.urlPolicy = urlPolicy;
    }

    /** @throws InvalidWebhookUrlException if the URL isn't allowed */
    WebhookEndpoint set(MerchantId merchantId, String url) {
        URI checked = urlPolicy.parse(url);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        return endpoints.save(merchantId, checked, WebhookSecrets.generate(), now);
    }

    /** @throws WebhookEndpointNotFoundException if the merchant has none */
    @Transactional(readOnly = true)
    WebhookEndpoint get(MerchantId merchantId) {
        return endpoints.find(merchantId).orElseThrow(WebhookEndpointNotFoundException::new);
    }

    /**
     * Removes the endpoint and cancels deliveries that weren't sent yet.
     *
     * @throws WebhookEndpointNotFoundException if the merchant has none
     */
    void delete(MerchantId merchantId) {
        if (!endpoints.delete(merchantId)) {
            throw new WebhookEndpointNotFoundException();
        }
        deliveries.cancelPending(merchantId);
    }
}
