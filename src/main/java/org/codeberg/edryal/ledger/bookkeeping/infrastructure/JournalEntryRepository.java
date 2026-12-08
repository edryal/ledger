package org.codeberg.edryal.ledger.bookkeeping.infrastructure;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.DuplicateReferenceException;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.domain.JournalEntry;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JournalEntryRepository {

    private final JdbcClient jdbc;

    public JournalEntryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Writes the entry, all its postings and the accounts' new balances in one statement, so one round trip to the
     * database instead of one per row.
     *
     * <p>Each {@code WITH} part is a data-modifying statement. PostgreSQL runs them all as one statement, and checks
     * the foreign key from {@code postings} to {@code journal_entries} at its end, when the entry exists. The postings
     * and balances are passed as arrays, one per column, and {@code unnest} turns them back into rows.
     *
     * @param newBalances the balance of each account after this entry, the balance rows must be locked already
     * @throws DuplicateReferenceException if an entry with the same reference exists
     */
    public void insert(JournalEntry entry, Map<AccountId, Long> newBalances) {
        List<Posting> postings = entry.postings();
        String sql = """
                WITH new_entry AS (
                    INSERT INTO journal_entries (id, reference, description, posted_at)
                    VALUES (:entryId, :reference, :description, :postedAt)
                ),
                new_postings AS (
                    INSERT INTO postings (id, entry_id, account_id, direction, amount, currency, posted_at)
                    SELECT posting.id, :entryId, posting.account_id, posting.direction, posting.amount,
                           posting.currency, :postedAt
                    FROM unnest(:postingIds::uuid[], :accountIds::uuid[], :directions::text[], :amounts::bigint[],
                                :currencies::text[])
                        AS posting (id, account_id, direction, amount, currency)
                )
                UPDATE account_balances
                SET balance = new_balance.balance, updated_at = now()
                FROM unnest(:balanceAccountIds::uuid[], :balances::bigint[]) AS new_balance (account_id, balance)
                WHERE account_balances.account_id = new_balance.account_id
                """;
        OffsetDateTime postedAt = entry.postedAt().atOffset(ZoneOffset.UTC);
        UUID[] postingIds = postings.stream().map(posting -> UUID.randomUUID()).toArray(UUID[]::new);
        UUID[] accountIds = postings.stream().map(posting -> posting.accountId().value()).toArray(UUID[]::new);
        String[] directions = postings.stream().map(posting -> posting.direction().name()).toArray(String[]::new);
        Long[] amounts = postings.stream().map(posting -> posting.amount().minorUnits()).toArray(Long[]::new);
        String[] currencies = postings.stream().map(JournalEntryRepository::currencyCode).toArray(String[]::new);
        UUID[] balanceAccountIds = newBalances.keySet().stream().map(AccountId::value).toArray(UUID[]::new);
        Long[] balances = newBalances.values().toArray(Long[]::new);

        try {
            jdbc.sql(sql)
                    .param("entryId", entry.id().value())
                    .param("reference", entry.reference())
                    .param("description", entry.description())
                    .param("postedAt", postedAt)
                    .param("postingIds", postingIds)
                    .param("accountIds", accountIds)
                    .param("directions", directions)
                    .param("amounts", amounts)
                    .param("currencies", currencies)
                    .param("balanceAccountIds", balanceAccountIds)
                    .param("balances", balances)
                    .update();
        } catch (DuplicateKeyException e) {
            throw new DuplicateReferenceException(entry.reference());
        }
    }

    private static String currencyCode(Posting posting) {
        return posting.amount().currency().getCurrencyCode();
    }
}
