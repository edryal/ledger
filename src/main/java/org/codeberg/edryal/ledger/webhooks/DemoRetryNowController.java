package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import org.codeberg.edryal.ledger.merchants.Merchant;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo only: ends the wait before the next attempt, so nobody has to watch a countdown of several minutes. Exists only
 * with the {@code demo} profile. The dispatcher then sends the webhooks like any others, and a failure still counts.
 *
 * <p>A webhook that's being sent right now also looks like it's waiting, so it can be sent twice. That can always
 * happen with webhooks, and receivers recognize the second one by its ID.
 */
@RestController
@Profile("demo")
class DemoRetryNowController {

    private final JdbcClient jdbc;

    DemoRetryNowController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @param webhooks how many are due now */
    record RetryNowResponse(int webhooks) {
    }

    @PostMapping("/demo/api/webhook-deliveries/retry-now")
    RetryNowResponse retryNow(Merchant merchant) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String sql = """
                UPDATE webhook_deliveries
                SET next_attempt_at = :now
                WHERE merchant_id = :merchantId AND status = 'PENDING' AND attempts > 0 AND next_attempt_at > :now
                """;
        int updated = jdbc.sql(sql)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("merchantId", merchant.id().value())
                .update();
        return new RetryNowResponse(updated);
    }
}
