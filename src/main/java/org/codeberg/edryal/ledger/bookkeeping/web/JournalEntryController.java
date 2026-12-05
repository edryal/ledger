package org.codeberg.edryal.ledger.bookkeeping.web;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.Direction;
import org.codeberg.edryal.ledger.bookkeeping.JournalEntryId;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.application.Cursor;
import org.codeberg.edryal.ledger.bookkeeping.application.JournalPage;
import org.codeberg.edryal.ledger.bookkeeping.application.LedgerQueries;
import org.codeberg.edryal.ledger.bookkeeping.domain.JournalEntry;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

@RestController
class JournalEntryController {

    private final LedgerQueries queries;

    JournalEntryController(LedgerQueries queries) {
        this.queries = queries;
    }

    record JournalResponse(List<EntryResponse> data, String nextCursor) {
    }

    record EntryResponse(
            UUID id,
            String reference,
            String description,
            Instant postedAt,
            List<PostingResponse> postings) {
    }

    record PostingResponse(UUID accountId, Direction direction, MoneyBody amount) {
    }

    /** The whole journal, newest first. Open to everyone until operator authentication exists (M5). */
    @GetMapping("/v1/journal-entries")
    JournalResponse journal(
            @RequestParam Optional<String> cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        JournalPage page = queries.journal(cursor.map(Cursor::decode), limit);
        return new JournalResponse(
                page.entries().stream().map(JournalEntryController::toResponse).toList(),
                page.next().map(Cursor::encode).orElse(null));
    }

    @GetMapping("/v1/journal-entries/{id}")
    EntryResponse get(@PathVariable UUID id) {
        return toResponse(queries.entry(new JournalEntryId(id)));
    }

    private static EntryResponse toResponse(JournalEntry entry) {
        return new EntryResponse(
                entry.id().value(),
                entry.reference(),
                entry.description(),
                entry.postedAt(),
                entry.postings().stream().map(JournalEntryController::toResponse).toList());
    }

    private static PostingResponse toResponse(Posting posting) {
        return new PostingResponse(posting.accountId().value(), posting.direction(), MoneyBody.from(posting.amount()));
    }
}
