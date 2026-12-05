package org.codeberg.edryal.ledger.bookkeeping.application;

import java.util.List;
import java.util.Optional;

import org.codeberg.edryal.ledger.bookkeeping.domain.JournalEntry;

/** One page of the journal, newest first. {@code next} is empty on the last page. */
public record JournalPage(List<JournalEntry> entries, Optional<Cursor> next) {
}
