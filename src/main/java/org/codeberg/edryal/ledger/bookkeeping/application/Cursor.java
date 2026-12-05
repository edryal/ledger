package org.codeberg.edryal.ledger.bookkeeping.application;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Position in a list sorted newest first: the last item a client has seen. In a statement that's a posting, in the
 * journal an entry. Sent to clients as an opaque string, so they can't build or edit cursors themselves.
 *
 * @param id the item's ID, which breaks ties between items posted at the same instant
 */
public record Cursor(Instant postedAt, UUID id) {

    public String encode() {
        String raw = postedAt.toString() + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** @throws InvalidCursorException if the text isn't a cursor produced by {@link #encode()} */
    public static Cursor decode(String text) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 2);
            return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw new InvalidCursorException(text);
        }
    }
}
