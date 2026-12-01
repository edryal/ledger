package org.codeberg.edryal.ledger.merchants;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class MerchantRepository {

    private final JdbcClient jdbc;

    MerchantRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insert(Merchant merchant) {
        String sql = """
                INSERT INTO merchants (id, name, currency, balance_account_id, fee_basis_points, fee_fixed, created_at)
                VALUES (:id, :name, :currency, :balanceAccountId, :feeBasisPoints, :feeFixed, :createdAt)
                """;
        jdbc.sql(sql)
                .param("id", merchant.id().value())
                .param("name", merchant.name())
                .param("currency", merchant.currency().getCurrencyCode())
                .param("balanceAccountId", merchant.balanceAccount().value())
                .param("feeBasisPoints", merchant.feeSchedule().basisPoints())
                .param("feeFixed", merchant.feeSchedule().fixed().minorUnits())
                .param("createdAt", merchant.createdAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    void insertApiKey(MerchantId merchantId, byte[] keyHash, String keyPrefix, Instant createdAt) {
        String sql = """
                INSERT INTO api_keys (id, merchant_id, key_hash, key_prefix, created_at)
                VALUES (:id, :merchantId, :keyHash, :keyPrefix, :createdAt)
                """;
        jdbc.sql(sql)
                .param("id", UUID.randomUUID())
                .param("merchantId", merchantId.value())
                .param("keyHash", keyHash)
                .param("keyPrefix", keyPrefix)
                .param("createdAt", createdAt.atOffset(ZoneOffset.UTC))
                .update();
    }

    Optional<Merchant> findById(MerchantId id) {
        String sql = """
                SELECT id, name, currency, balance_account_id, fee_basis_points, fee_fixed, created_at
                FROM merchants
                WHERE id = :id
                """;
        return jdbc.sql(sql).param("id", id.value()).query(MerchantRepository::merchant).optional();
    }

    Optional<Merchant> findByApiKeyHash(byte[] keyHash) {
        String sql = """
                SELECT m.id, m.name, m.currency, m.balance_account_id, m.fee_basis_points, m.fee_fixed, m.created_at
                FROM api_keys k
                JOIN merchants m ON m.id = k.merchant_id
                WHERE k.key_hash = :keyHash AND k.revoked_at IS NULL
                """;
        return jdbc.sql(sql).param("keyHash", keyHash).query(MerchantRepository::merchant).optional();
    }

    private static Merchant merchant(ResultSet resultSet, int rowNum) throws SQLException {
        Currency currency = Currency.getInstance(resultSet.getString("currency"));
        var feeSchedule = new FeeSchedule(
                resultSet.getInt("fee_basis_points"),
                Money.of(resultSet.getLong("fee_fixed"), currency));

        return new Merchant(
                new MerchantId(resultSet.getObject("id", UUID.class)),
                resultSet.getString("name"),
                currency,
                new AccountId(resultSet.getObject("balance_account_id", UUID.class)),
                feeSchedule,
                resultSet.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
