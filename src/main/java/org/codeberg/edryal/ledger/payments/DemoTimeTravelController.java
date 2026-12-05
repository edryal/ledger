package org.codeberg.edryal.ledger.payments;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo only: makes an authorization's 7 days pass now, so the dashboard can show expiry without waiting a week.
 * Exists only with the {@code demo} profile. The expiry job then expires the payment like any other.
 *
 * <p>Writes {@code expires_at} directly and leaves {@code version} alone: the job loads the payment fresh, and a
 * merchant request in flight would still be stopped by the status check.
 */
@RestController
@Profile("demo")
class DemoTimeTravelController {

    private final JdbcClient jdbc;

    DemoTimeTravelController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record FastForwardResponse(UUID paymentId, Instant expiresAt) {
    }

    /**
     * @throws PaymentNotFoundException        if there is no such payment
     * @throws InvalidStateTransitionException if the payment isn't {@code AUTHORIZED}
     */
    @PostMapping("/demo/api/payments/{id}/fast-forward")
    FastForwardResponse fastForward(@PathVariable UUID id) {
        var paymentId = new PaymentId(id);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String sql = "UPDATE payments SET expires_at = :now WHERE id = :id AND status = 'AUTHORIZED'";
        int updated = jdbc.sql(sql).param("now", now.atOffset(ZoneOffset.UTC)).param("id", id).update();
        if (updated == 1) {
            return new FastForwardResponse(id, now);
        }

        String statusSql = "SELECT status FROM payments WHERE id = :id";
        Optional<String> status = jdbc.sql(statusSql).param("id", id).query(String.class).optional();
        PaymentStatus current = PaymentStatus
                .valueOf(status.orElseThrow(() -> new PaymentNotFoundException(paymentId)));
        throw new InvalidStateTransitionException(paymentId, current, "fast-forward");
    }
}
