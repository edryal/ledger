package org.codeberg.edryal.ledger.webhooks;

import java.net.URI;
import java.util.UUID;

/**
 * A delivery the dispatcher has claimed for one attempt, with where to send it.
 *
 * @param attempts the attempts before this one, used to record the result only if nobody else has meanwhile
 */
record ClaimedDelivery(UUID id, String payload, int attempts, URI url, String secret) {
}
