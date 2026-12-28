package org.codeberg.edryal.ledger.webhooks;

import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class WebhookDeliveryRepository {

    private final JdbcClient jdbc;

    WebhookDeliveryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Adds a pending delivery, due now. Does nothing if the event already has one. */
    void insertIfNew(UUID id, WebhookEvent event, String payload, Instant now) {
        String sql = """
                INSERT INTO webhook_deliveries
                    (id, merchant_id, event_key, event_type, payload, status, next_attempt_at, created_at)
                VALUES (:id, :merchantId, :eventKey, :eventType, :payload, 'PENDING', :now, :now)
                ON CONFLICT (event_key) DO NOTHING
                """;
        jdbc.sql(sql)
                .param("id", id)
                .param("merchantId", event.merchantId().value())
                .param("eventKey", event.key())
                .param("eventType", event.type())
                .param("payload", payload)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
    }

    /**
     * Claims up to {@code limit} due deliveries by moving their next attempt to {@code leaseUntil}, and returns them
     * with their endpoint.
     *
     * <p>One statement, so it's atomic without a transaction around it. {@code FOR UPDATE OF d SKIP LOCKED} makes a
     * second dispatcher running at the same moment skip the deliveries this one is claiming, instead of waiting for
     * them. {@code OF d} locks only deliveries, so endpoints stay free to change. Once claimed, a delivery isn't due
     * until the lease ends, so no one else picks it up while it's being sent. If the app crashes mid-send, the lease
     * runs out and it's sent again.
     *
     * <p>The join skips deliveries without an endpoint, which can only be ones written while the endpoint was being
     * removed. They stay {@code PENDING} and never fill a batch.
     */
    List<ClaimedDelivery> claimDue(Instant now, Instant leaseUntil, int limit) {
        String sql = """
                WITH due AS (
                    SELECT d.id, e.url, e.secret
                    FROM webhook_deliveries d
                    JOIN webhook_endpoints e ON e.merchant_id = d.merchant_id
                    WHERE d.status = 'PENDING' AND d.next_attempt_at <= :now
                    ORDER BY d.next_attempt_at
                    LIMIT :limit
                    FOR UPDATE OF d SKIP LOCKED
                )
                UPDATE webhook_deliveries d
                SET next_attempt_at = :leaseUntil
                FROM due
                WHERE d.id = due.id
                RETURNING d.id, d.payload, d.attempts, due.url, due.secret
                """;
        return jdbc.sql(sql)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("leaseUntil", leaseUntil.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .query(WebhookDeliveryRepository::claimed)
                .list();
    }

    private static ClaimedDelivery claimed(ResultSet resultSet, int rowNum) throws SQLException {
        return new ClaimedDelivery(
                resultSet.getObject("id", UUID.class),
                resultSet.getString("payload"),
                resultSet.getInt("attempts"),
                URI.create(resultSet.getString("url")),
                resultSet.getString("secret"));
    }

    /**
     * Records a successful attempt. Only if the delivery is still the way it was claimed, so a late answer after the
     * lease ran out can't overwrite a newer attempt.
     */
    void recordDelivered(ClaimedDelivery delivery, Instant now) {
        String sql = """
                UPDATE webhook_deliveries
                SET status = 'DELIVERED', attempts = attempts + 1, last_attempt_at = :now, delivered_at = :now,
                    last_error = NULL
                WHERE id = :id AND status = 'PENDING' AND attempts = :attempts
                """;
        jdbc.sql(sql)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("id", delivery.id())
                .param("attempts", delivery.attempts())
                .update();
    }

    /**
     * Records a failed attempt, with the same condition as {@link #recordDelivered}.
     *
     * @param nextAttemptAt when to try again, or empty to give up ({@code DEAD})
     */
    void recordFailed(ClaimedDelivery delivery, Instant now, String error, Optional<Instant> nextAttemptAt) {
        String sql = """
                UPDATE webhook_deliveries
                SET status = :status, attempts = attempts + 1, last_attempt_at = :now, last_error = :error,
                    next_attempt_at = :nextAttemptAt
                WHERE id = :id AND status = 'PENDING' AND attempts = :attempts
                """;
        DeliveryStatus status = nextAttemptAt.isPresent() ? DeliveryStatus.PENDING : DeliveryStatus.DEAD;
        jdbc.sql(sql)
                .param("status", status.name())
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("error", error)
                .param("nextAttemptAt", nextAttemptAt.orElse(now).atOffset(ZoneOffset.UTC))
                .param("id", delivery.id())
                .param("attempts", delivery.attempts())
                .update();
    }

    /** Cancels the merchant's pending deliveries, when it removes its endpoint. */
    void cancelPending(MerchantId merchantId) {
        String sql = """
                UPDATE webhook_deliveries
                SET status = 'CANCELLED'
                WHERE merchant_id = :merchantId AND status = 'PENDING'
                """;
        jdbc.sql(sql).param("merchantId", merchantId.value()).update();
    }

    /** The merchant's deliveries, newest first, optionally only those with one status. */
    List<Delivery> findByMerchant(MerchantId merchantId, Optional<DeliveryStatus> status, int limit) {
        String sql = """
                SELECT id, event_type, payload, status, attempts, next_attempt_at, last_attempt_at, last_error,
                       created_at, delivered_at
                FROM webhook_deliveries
                WHERE merchant_id = :merchantId AND (CAST(:status AS text) IS NULL OR status = :status)
                ORDER BY created_at DESC, id DESC
                LIMIT :limit
                """;
        return jdbc.sql(sql)
                .param("merchantId", merchantId.value())
                .param("status", status.map(DeliveryStatus::name).orElse(null))
                .param("limit", limit)
                .query(WebhookDeliveryRepository::delivery)
                .list();
    }

    Optional<Delivery> find(MerchantId merchantId, UUID id) {
        String sql = """
                SELECT id, event_type, payload, status, attempts, next_attempt_at, last_attempt_at, last_error,
                       created_at, delivered_at
                FROM webhook_deliveries
                WHERE merchant_id = :merchantId AND id = :id
                """;
        return jdbc.sql(sql)
                .param("merchantId", merchantId.value())
                .param("id", id)
                .query(WebhookDeliveryRepository::delivery)
                .optional();
    }

    private static Delivery delivery(ResultSet resultSet, int rowNum) throws SQLException {
        DeliveryStatus status = DeliveryStatus.valueOf(resultSet.getString("status"));
        Optional<Instant> nextAttemptAt = status == DeliveryStatus.PENDING
                ? instant(resultSet, "next_attempt_at")
                : Optional.empty();
        return new Delivery(
                resultSet.getObject("id", UUID.class),
                resultSet.getString("event_type"),
                resultSet.getString("payload"),
                status,
                resultSet.getInt("attempts"),
                nextAttemptAt,
                instant(resultSet, "last_attempt_at"),
                Optional.ofNullable(resultSet.getString("last_error")),
                instant(resultSet, "created_at").orElseThrow(),
                instant(resultSet, "delivered_at"));
    }

    private static Optional<Instant> instant(ResultSet resultSet, String column) throws SQLException {
        return Optional.ofNullable(resultSet.getObject(column, OffsetDateTime.class)).map(OffsetDateTime::toInstant);
    }

    /**
     * Puts a dead delivery back in the queue, due now, with a fresh set of attempts.
     *
     * @return whether it was dead and is pending now
     */
    boolean retryDead(MerchantId merchantId, UUID id, Instant now) {
        String sql = """
                UPDATE webhook_deliveries
                SET status = 'PENDING', attempts = 0, next_attempt_at = :now
                WHERE merchant_id = :merchantId AND id = :id AND status = 'DEAD'
                """;
        int updated = jdbc.sql(sql)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("merchantId", merchantId.value())
                .param("id", id)
                .update();
        return updated == 1;
    }
}
