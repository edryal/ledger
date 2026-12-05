package org.codeberg.edryal.ledger.payments;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Expires authorizations that weren't captured or voided within {@link Payment#AUTHORIZATION_LIFETIME}, so the money
 * goes back to the customer.
 *
 * <p>Each payment is expired in its own transaction, so one failure doesn't undo the others. A merchant can capture
 * or void at the same moment: {@code @Version} or the status check then stops one of the two, and the payment is
 * skipped here.
 */
@Component
class AuthorizationExpiry {

    /** At most this many payments per run. The next run picks up the rest. */
    static final int BATCH_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(AuthorizationExpiry.class);

    private final PaymentRepository payments;
    private final PaymentService service;

    AuthorizationExpiry(PaymentRepository payments, PaymentService service) {
        this.payments = payments;
        this.service = service;
    }

    /** @return how many payments were expired */
    int expireDue(Instant now) {
        List<UUID> due = payments.findIdsToExpire(now, Limit.of(BATCH_SIZE));
        int expired = 0;
        for (UUID id : due) {
            if (tryExpire(new PaymentId(id), now)) {
                expired++;
            }
        }
        if (expired > 0) {
            log.info("expired {} of {} due authorizations", expired, due.size());
        }
        return expired;
    }

    /** @return true if the payment was expired, false if it was skipped */
    boolean tryExpire(PaymentId id, Instant now) {
        try {
            service.expire(id, now);
            return true;
        } catch (ObjectOptimisticLockingFailureException | InvalidStateTransitionException e) {
            log.info("payment {} was changed by a merchant while expiring, skipped", id);
            return false;
        } catch (RuntimeException e) {
            // Logged and skipped, so one broken payment can't stop the others. It stays due, so it's retried next run.
            log.error("could not expire payment {}", id, e);
            return false;
        }
    }
}
