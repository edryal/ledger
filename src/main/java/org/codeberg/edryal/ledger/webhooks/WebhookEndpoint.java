package org.codeberg.edryal.ledger.webhooks;

import java.net.URI;
import java.time.Instant;

import org.codeberg.edryal.ledger.merchants.MerchantId;

/**
 * Where a merchant receives webhooks.
 *
 * @param secret signs every request
 */
record WebhookEndpoint(MerchantId merchantId, URI url, String secret, Instant createdAt, Instant updatedAt) {
}
