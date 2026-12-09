/**
 * Webhooks: tells merchants about their payments by calling their URL with a signed JSON body.
 *
 * <p>A merchant registers one endpoint. Payment events become rows in {@code webhook_deliveries} (an outbox), and a
 * dispatcher sends them and retries failures with backoff.
 */
package org.codeberg.edryal.ledger.webhooks;
