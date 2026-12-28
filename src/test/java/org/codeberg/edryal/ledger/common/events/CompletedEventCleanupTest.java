package org.codeberg.edryal.ledger.common.events;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CompletedEventCleanupTest {

    @Autowired
    CompletedEventCleanup cleanup;

    @Autowired
    JdbcClient jdbc;

    @Test
    void deletesOnlyHandledEventsOlderThanAWeek() {
        Instant now = Instant.now();
        UUID oldCompleted = insert(now.minus(Duration.ofDays(8)), now.minus(Duration.ofDays(8)));
        UUID recentCompleted = insert(now.minus(Duration.ofDays(8)), now.minus(Duration.ofDays(6)));
        UUID oldUnhandled = insert(now.minus(Duration.ofDays(8)), null);
        List<UUID> ids = List.of(oldCompleted, recentCompleted, oldUnhandled);
        try {
            cleanup.deleteOldEvents();

            String sql = "SELECT id FROM event_publication WHERE id IN (:ids)";
            List<UUID> left = jdbc.sql(sql).param("ids", ids).query(UUID.class).list();
            assertThat(left).containsExactlyInAnyOrder(recentCompleted, oldUnhandled);
        } finally {
            String sql = "DELETE FROM event_publication WHERE id IN (:ids)";
            jdbc.sql(sql).param("ids", ids).update();
        }
    }

    private UUID insert(Instant publishedAt, Instant completedAt) {
        UUID id = UUID.randomUUID();
        String sql = """
                INSERT INTO event_publication
                    (id, listener_id, event_type, serialized_event, publication_date, completion_date, status,
                     completion_attempts)
                VALUES (:id, 'test.CleanupListener', 'java.lang.String', '"cleanup test"', :publishedAt, :completedAt,
                        :status, 1)
                """;
        jdbc.sql(sql)
                .param("id", id)
                .param("publishedAt", publishedAt.atOffset(ZoneOffset.UTC))
                .param("completedAt", completedAt == null ? null : completedAt.atOffset(ZoneOffset.UTC))
                .param("status", completedAt == null ? "PUBLISHED" : "COMPLETED")
                .update();
        return id;
    }
}
