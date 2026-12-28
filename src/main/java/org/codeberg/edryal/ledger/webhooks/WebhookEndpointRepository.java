package org.codeberg.edryal.ledger.webhooks;

import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class WebhookEndpointRepository {

    private final JdbcClient jdbc;

    WebhookEndpointRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Creates the merchant's endpoint, or changes its URL. An existing endpoint keeps its secret and
     * {@code created_at}, so receivers don't have to change anything when the URL moves.
     */
    WebhookEndpoint save(MerchantId merchantId, URI url, String newSecret, Instant now) {
        String sql = """
                INSERT INTO webhook_endpoints (merchant_id, url, secret, created_at, updated_at)
                VALUES (:merchantId, :url, :secret, :now, :now)
                ON CONFLICT (merchant_id) DO UPDATE SET url = excluded.url, updated_at = excluded.updated_at
                RETURNING merchant_id, url, secret, created_at, updated_at
                """;
        return jdbc.sql(sql)
                .param("merchantId", merchantId.value())
                .param("url", url.toString())
                .param("secret", newSecret)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(WebhookEndpointRepository::endpoint)
                .single();
    }

    Optional<WebhookEndpoint> find(MerchantId merchantId) {
        String sql = """
                SELECT merchant_id, url, secret, created_at, updated_at
                FROM webhook_endpoints
                WHERE merchant_id = :merchantId
                """;
        return jdbc.sql(sql)
                .param("merchantId", merchantId.value())
                .query(WebhookEndpointRepository::endpoint)
                .optional();
    }

    private static WebhookEndpoint endpoint(ResultSet resultSet, int rowNum) throws SQLException {
        var merchantId = new MerchantId(resultSet.getObject("merchant_id", UUID.class));
        URI url = URI.create(resultSet.getString("url"));
        Instant createdAt = resultSet.getObject("created_at", OffsetDateTime.class).toInstant();
        Instant updatedAt = resultSet.getObject("updated_at", OffsetDateTime.class).toInstant();
        return new WebhookEndpoint(merchantId, url, resultSet.getString("secret"), createdAt, updatedAt);
    }

    /**
     * Keeps the merchant's endpoint from being deleted until the current transaction ends.
     *
     * <p>{@code FOR KEY SHARE} is the weakest row lock. It blocks a {@code DELETE}, but not a change of the URL or
     * another {@code FOR KEY SHARE}. If a delete is already running, this waits for it and then finds nothing.
     *
     * @return whether the merchant has an endpoint
     */
    boolean lock(MerchantId merchantId) {
        String sql = "SELECT merchant_id FROM webhook_endpoints WHERE merchant_id = :merchantId FOR KEY SHARE";
        return jdbc.sql(sql).param("merchantId", merchantId.value()).query(UUID.class).optional().isPresent();
    }

    /** @return whether there was an endpoint to delete */
    boolean delete(MerchantId merchantId) {
        String sql = "DELETE FROM webhook_endpoints WHERE merchant_id = :merchantId";
        return jdbc.sql(sql).param("merchantId", merchantId.value()).update() == 1;
    }
}
