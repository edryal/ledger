package org.codeberg.edryal.ledger.bookkeeping.demo;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Currency;
import java.util.Optional;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountNotFoundException;
import org.codeberg.edryal.ledger.bookkeeping.JournalEntryId;
import org.codeberg.edryal.ledger.bookkeeping.JournalEntryNotFoundException;
import org.codeberg.edryal.ledger.common.Money;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Demo only: breaks and repairs the ledger on purpose, so the dashboard can show that the integrity check notices and
 * that the journal can't be rewritten. Exists only with the {@code demo} profile.
 *
 * <p>It lives in {@code bookkeeping} because these are bookkeeping's tables. No other module writes them.
 */
@Component
@Profile("demo")
class LedgerTampering {

    private final JdbcClient jdbc;

    LedgerTampering(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Adds {@code delta} to the stored balance only, like someone editing the table by hand. The postings don't
     * change, so the balance no longer equals their sum.
     *
     * @throws AccountNotFoundException  if the account doesn't exist
     * @throws TamperingRefusedException for system accounts, which the demo leaves alone
     */
    @Transactional
    Money tamper(AccountId id, long delta) {
        String type = accountType(id);
        if (type.startsWith("PLATFORM_")) {
            throw new TamperingRefusedException("the demo only tampers with customer and merchant accounts");
        }

        String sql = """
                UPDATE account_balances
                SET balance = balance + :delta, updated_at = now()
                WHERE account_id = :id
                """;
        jdbc.sql(sql).param("delta", delta).param("id", id.value()).update();
        return storedBalance(id);
    }

    /**
     * Sets the stored balance back to the sum of the account's postings, with the same rule the integrity check uses.
     * The journal is the truth, the stored balance is only a copy of it. Running it twice changes nothing.
     *
     * @throws AccountNotFoundException if the account doesn't exist
     */
    @Transactional
    Money repair(AccountId id) {
        accountType(id);

        // Locked like the ledger locks it, so a payment can't change the balance between the sum and the update.
        String lock = "SELECT balance FROM account_balances WHERE account_id = :id FOR UPDATE";
        jdbc.sql(lock).param("id", id.value()).query(Long.class).single();

        String sql = """
                UPDATE account_balances
                SET balance = (
                        SELECT coalesce(sum(CASE WHEN p.direction = a.normal_side THEN p.amount ELSE -p.amount END), 0)
                        FROM (SELECT id, CASE category WHEN 'ASSET' THEN 'DEBIT' ELSE 'CREDIT' END AS normal_side
                              FROM accounts
                              WHERE id = :id) a
                        LEFT JOIN postings p ON p.account_id = a.id
                    ),
                    updated_at = now()
                WHERE account_id = :id
                """;
        jdbc.sql(sql).param("id", id.value()).update();
        return storedBalance(id);
    }

    /**
     * Tries to multiply the amounts of an entry's postings by 100. The database refuses, because postings are
     * append-only (a trigger rejects every {@code UPDATE}).
     *
     * @return the database's error message
     * @throws JournalEntryNotFoundException if the entry doesn't exist
     * @throws IllegalStateException         if the update went through, which means the trigger is missing
     */
    String rewriteHistory(JournalEntryId id) {
        String exists = "SELECT count(*) FROM journal_entries WHERE id = :id";
        if (jdbc.sql(exists).param("id", id.value()).query(Long.class).single() == 0) {
            throw new JournalEntryNotFoundException(id);
        }

        try {
            String sql = "UPDATE postings SET amount = amount * 100 WHERE entry_id = :id";
            jdbc.sql(sql).param("id", id.value()).update();
        } catch (DataAccessException e) {
            return firstLine(e.getMostSpecificCause().getMessage());
        }
        throw new IllegalStateException(
                "postings of entry %s were changed, the append-only trigger is missing".formatted(id));
    }

    // PostgreSQL adds "Where: PL/pgSQL function ..." lines after the message itself.
    private static String firstLine(String message) {
        return message.lines().findFirst().orElse(message).replaceFirst("^ERROR: ", "");
    }

    private String accountType(AccountId id) {
        String sql = "SELECT type FROM accounts WHERE id = :id";
        Optional<String> type = jdbc.sql(sql).param("id", id.value()).query(String.class).optional();
        return type.orElseThrow(() -> new AccountNotFoundException(id));
    }

    private Money storedBalance(AccountId id) {
        String sql = """
                SELECT b.balance, a.currency
                FROM account_balances b
                JOIN accounts a ON a.id = b.account_id
                WHERE b.account_id = :id
                """;
        return jdbc.sql(sql).param("id", id.value()).query(LedgerTampering::money).single();
    }

    private static Money money(ResultSet resultSet, int rowNum) throws SQLException {
        Currency currency = Currency.getInstance(resultSet.getString("currency"));
        return Money.of(resultSet.getLong("balance"), currency);
    }
}
