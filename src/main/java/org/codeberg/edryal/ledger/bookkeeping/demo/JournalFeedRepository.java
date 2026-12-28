package org.codeberg.edryal.ledger.bookkeeping.demo;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.Direction;
import org.codeberg.edryal.ledger.bookkeeping.demo.FeedEntry.FeedPosting;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Demo only: reads the journal forwards, oldest first, while the public API reads it backwards in pages. */
@Repository
@Profile("demo")
class JournalFeedRepository {

    private final JdbcClient jdbc;

    JournalFeedRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record EntryKey(UUID id, Instant postedAt) {
    }

    /**
     * The entries posted at or after {@code from}. Needs only the index on (posted_at, id), so it's cheap to repeat.
     */
    List<EntryKey> findKeys(Instant from) {
        String sql = "SELECT id, posted_at FROM journal_entries WHERE posted_at >= :from";
        return jdbc.sql(sql).param("from", from.atOffset(ZoneOffset.UTC)).query(JournalFeedRepository::entryKey).list();
    }

    private static EntryKey entryKey(ResultSet resultSet, int rowNum) throws SQLException {
        Instant postedAt = resultSet.getObject("posted_at", OffsetDateTime.class).toInstant();
        return new EntryKey(resultSet.getObject("id", UUID.class), postedAt);
    }

    /** These entries with their postings, oldest first. One query however many there are. */
    List<FeedEntry> findEntries(Collection<UUID> ids) {
        String sql = """
                SELECT e.id, e.reference, e.description, e.posted_at, p.account_id, p.direction, p.amount, p.currency
                FROM journal_entries e
                JOIN postings p ON p.entry_id = e.id
                WHERE e.id = ANY (:ids::uuid[])
                ORDER BY e.posted_at, e.id, p.direction DESC, p.id
                """;
        List<EntryRow> rows = jdbc.sql(sql)
                .param("ids", ids.toArray(UUID[]::new))
                .query(JournalFeedRepository::entryRow)
                .list();

        // The rows of one entry follow each other. Each entry's list is filled while going through them.
        Map<UUID, FeedEntry> entries = new LinkedHashMap<>();
        for (EntryRow row : rows) {
            entries.computeIfAbsent(row.entry().id(), id -> row.entry()).postings().add(row.posting());
        }
        return List.copyOf(entries.values());
    }

    private record EntryRow(FeedEntry entry, FeedPosting posting) {
    }

    private static EntryRow entryRow(ResultSet resultSet, int rowNum) throws SQLException {
        var entry = new FeedEntry(
                resultSet.getObject("id", UUID.class),
                resultSet.getString("reference"),
                resultSet.getString("description"),
                resultSet.getObject("posted_at", OffsetDateTime.class).toInstant(),
                new ArrayList<>());
        Currency currency = Currency.getInstance(resultSet.getString("currency"));
        var posting = new FeedPosting(
                resultSet.getObject("account_id", UUID.class),
                Direction.valueOf(resultSet.getString("direction")),
                new MoneyBody(resultSet.getLong("amount"), currency));
        return new EntryRow(entry, posting);
    }
}
