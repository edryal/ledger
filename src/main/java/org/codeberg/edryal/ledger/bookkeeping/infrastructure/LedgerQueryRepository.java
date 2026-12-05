package org.codeberg.edryal.ledger.bookkeeping.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Direction;
import org.codeberg.edryal.ledger.bookkeeping.JournalEntryId;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.bookkeeping.application.Cursor;
import org.codeberg.edryal.ledger.bookkeeping.application.StatementLine;
import org.codeberg.edryal.ledger.bookkeeping.application.SystemAccountLine;
import org.codeberg.edryal.ledger.bookkeeping.domain.JournalEntry;
import org.codeberg.edryal.ledger.common.Money;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-only queries: account statements and journal entries. */
@Repository
public class LedgerQueryRepository {

    private final JdbcClient jdbc;

    public LedgerQueryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Postings of one account, newest first. With a cursor, only postings older than the cursor
     * are returned. Returns at most {@code limit} lines.
     */
    public List<StatementLine> findStatement(AccountId accountId, Optional<Cursor> after, int limit) {
        if (after.isEmpty()) {
            String sql = """
                    SELECT p.id, p.entry_id, e.reference, e.description, p.direction, p.amount, p.currency, p.posted_at
                    FROM postings p
                    JOIN journal_entries e ON e.id = p.entry_id
                    WHERE p.account_id = :accountId
                    ORDER BY p.posted_at DESC, p.id DESC
                    LIMIT :limit
                    """;
            return jdbc.sql(sql)
                    .param("accountId", accountId.value())
                    .param("limit", limit)
                    .query(LedgerQueryRepository::statementLine)
                    .list();
        }

        Cursor cursor = after.get();
        String sql = """
                SELECT p.id, p.entry_id, e.reference, e.description, p.direction, p.amount, p.currency, p.posted_at
                FROM postings p
                JOIN journal_entries e ON e.id = p.entry_id
                WHERE p.account_id = :accountId
                  AND (p.posted_at, p.id) < (:cursorAt, :cursorId)
                ORDER BY p.posted_at DESC, p.id DESC
                LIMIT :limit
                """;
        return jdbc.sql(sql)
                .param("accountId", accountId.value())
                .param("cursorAt", cursor.postedAt().atOffset(ZoneOffset.UTC))
                .param("cursorId", cursor.id())
                .param("limit", limit)
                .query(LedgerQueryRepository::statementLine)
                .list();
    }

    /**
     * Journal entries with their postings, newest first. With a cursor, only entries older than the cursor are
     * returned. Returns at most {@code limit} entries.
     *
     * <p>Two queries whatever the page size: one for the entries, one for all their postings.
     */
    public List<JournalEntry> findJournal(Optional<Cursor> after, int limit) {
        List<IdentifiedHeader> headers = findJournalHeaders(after, limit);
        if (headers.isEmpty()) {
            return List.of();
        }

        Map<UUID, List<Posting>> postingsByEntry = findPostingsOf(headers.stream().map(IdentifiedHeader::id).toList());
        return headers.stream()
                .map(
                        header -> header.header()
                                .toEntry(new JournalEntryId(header.id()), postingsByEntry.get(header.id())))
                .toList();
    }

    private List<IdentifiedHeader> findJournalHeaders(Optional<Cursor> after, int limit) {
        if (after.isEmpty()) {
            String sql = """
                    SELECT id, reference, description, posted_at
                    FROM journal_entries
                    ORDER BY posted_at DESC, id DESC
                    LIMIT :limit
                    """;
            return jdbc.sql(sql).param("limit", limit).query(LedgerQueryRepository::identifiedHeader).list();
        }

        Cursor cursor = after.get();
        String sql = """
                SELECT id, reference, description, posted_at
                FROM journal_entries
                WHERE (posted_at, id) < (:cursorAt, :cursorId)
                ORDER BY posted_at DESC, id DESC
                LIMIT :limit
                """;
        return jdbc.sql(sql)
                .param("cursorAt", cursor.postedAt().atOffset(ZoneOffset.UTC))
                .param("cursorId", cursor.id())
                .param("limit", limit)
                .query(LedgerQueryRepository::identifiedHeader)
                .list();
    }

    private static IdentifiedHeader identifiedHeader(ResultSet resultSet, int rowNum) throws SQLException {
        UUID id = resultSet.getObject("id", UUID.class);
        return new IdentifiedHeader(id, entryHeader(resultSet, rowNum));
    }

    // Postings in the same order as findPostings, grouped by entry.
    private Map<UUID, List<Posting>> findPostingsOf(List<UUID> entryIds) {
        String sql = """
                SELECT entry_id, account_id, direction, amount, currency
                FROM postings
                WHERE entry_id IN (:entryIds)
                ORDER BY entry_id, direction DESC, id
                """;
        List<EntryPosting> rows = jdbc.sql(sql)
                .param("entryIds", entryIds)
                .query(LedgerQueryRepository::entryPosting)
                .list();

        Map<UUID, List<Posting>> postingsByEntry = new LinkedHashMap<>();
        for (EntryPosting row : rows) {
            postingsByEntry.computeIfAbsent(row.entryId(), entryId -> new ArrayList<>()).add(row.posting());
        }
        return postingsByEntry;
    }

    private static EntryPosting entryPosting(ResultSet resultSet, int rowNum) throws SQLException {
        UUID entryId = resultSet.getObject("entry_id", UUID.class);
        return new EntryPosting(entryId, posting(resultSet, rowNum));
    }

    /** The platform's own accounts, the ones with a code, with their balances. */
    public List<SystemAccountLine> findSystemAccounts() {
        String sql = """
                SELECT a.id, a.code, a.type, a.currency, b.balance
                FROM accounts a
                JOIN account_balances b ON b.account_id = a.id
                WHERE a.code IS NOT NULL
                ORDER BY a.code
                """;
        return jdbc.sql(sql).query(LedgerQueryRepository::systemAccountLine).list();
    }

    private static SystemAccountLine systemAccountLine(ResultSet resultSet, int rowNum) throws SQLException {
        var id = new AccountId(resultSet.getObject("id", UUID.class));
        // PLATFORM_HOLDS -> HOLDS
        var account = SystemAccount.valueOf(resultSet.getString("type").substring("PLATFORM_".length()));
        Currency currency = Currency.getInstance(resultSet.getString("currency"));
        Money balance = Money.of(resultSet.getLong("balance"), currency);
        return new SystemAccountLine(id, resultSet.getString("code"), account, balance);
    }

    public Optional<JournalEntry> findEntry(JournalEntryId id) {
        String sql = "SELECT reference, description, posted_at FROM journal_entries WHERE id = :id";
        Optional<EntryHeader> header = jdbc.sql(sql)
                .param("id", id.value())
                .query(LedgerQueryRepository::entryHeader)
                .optional();
        return header.map(found -> found.toEntry(id, findPostings(id)));
    }

    private List<Posting> findPostings(JournalEntryId entryId) {
        String sql = """
                SELECT account_id, direction, amount, currency
                FROM postings
                WHERE entry_id = :entryId
                ORDER BY direction DESC, id
                """;
        return jdbc.sql(sql).param("entryId", entryId.value()).query(LedgerQueryRepository::posting).list();
    }

    private record IdentifiedHeader(UUID id, EntryHeader header) {
    }

    private record EntryPosting(UUID entryId, Posting posting) {
    }

    /** The journal_entries row, before its postings are loaded. */
    private record EntryHeader(String reference, String description, OffsetDateTime postedAt) {

        JournalEntry toEntry(JournalEntryId id, List<Posting> postings) {
            return new JournalEntry(id, reference, description, postedAt.toInstant(), postings);
        }
    }

    private static EntryHeader entryHeader(ResultSet resultSet, int rowNum) throws SQLException {
        return new EntryHeader(
                resultSet.getString("reference"),
                resultSet.getString("description"),
                resultSet.getObject("posted_at", OffsetDateTime.class));
    }

    private static Posting posting(ResultSet resultSet, int rowNum) throws SQLException {
        return new Posting(
                new AccountId(resultSet.getObject("account_id", UUID.class)),
                Direction.valueOf(resultSet.getString("direction")),
                money(resultSet));
    }

    private static StatementLine statementLine(ResultSet resultSet, int rowNum) throws SQLException {
        return new StatementLine(
                resultSet.getObject("id", UUID.class),
                new JournalEntryId(resultSet.getObject("entry_id", UUID.class)),
                resultSet.getString("reference"),
                resultSet.getString("description"),
                Direction.valueOf(resultSet.getString("direction")),
                money(resultSet),
                resultSet.getObject("posted_at", OffsetDateTime.class).toInstant());
    }

    private static Money money(ResultSet resultSet) throws SQLException {
        Currency currency = Currency.getInstance(resultSet.getString("currency"));
        return Money.of(resultSet.getLong("amount"), currency);
    }
}
