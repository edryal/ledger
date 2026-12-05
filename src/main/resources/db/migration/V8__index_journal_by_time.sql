-- GET /v1/journal-entries lists entries newest first and pages with (posted_at, id) < cursor.
CREATE INDEX journal_entries_posted_idx ON journal_entries (posted_at DESC, id DESC);
