package org.codeberg.edryal.ledger.demo;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The demo shop's own server, where the ledger sends its webhooks. It plays a merchant: it only knows its secret and
 * what arrives over HTTP. It can be switched off, to see what the ledger does when nobody answers.
 *
 * <p>All methods are synchronized, because webhooks arrive at the same moment.
 */
@Component
@Profile("demo")
class DemoShop {

    /** Older ones are forgotten. */
    static final int KEPT = 200;

    private final JsonMapper json;
    private final Map<UUID, Received> received = new LinkedHashMap<>();
    private UUID merchantId;
    private String secret;
    private boolean online = true;

    DemoShop(JsonMapper json) {
        this.json = json;
    }

    /**
     * A webhook with a valid signature.
     *
     * @param times how often it arrived. The ledger sends it again if it didn't get the answer.
     */
    record Received(UUID eventId, String signature, Instant receivedAt, int times) {
    }

    record State(UUID merchantId, boolean online, List<Received> received) {
    }

    enum Answer {
        ACCEPTED,
        /** Switched off. */
        OFFLINE,
        /** Meant for another shop, e.g. from before starting over. */
        UNKNOWN_SHOP,
        WRONG_SIGNATURE
    }

    private record Event(UUID id) {
    }

    /** Opens the shop of a new economy: online, and without the old shop's webhooks. */
    synchronized void open(UUID merchantId, String secret) {
        this.merchantId = merchantId;
        this.secret = secret;
        online = true;
        received.clear();
    }

    synchronized void setOnline(boolean online) {
        this.online = online;
    }

    synchronized State state() {
        return new State(merchantId, online, List.copyOf(received.values()));
    }

    /** @param signature the {@code Ledger-Signature} header, or null if there was none */
    synchronized Answer receive(UUID merchantId, String signature, byte[] body, Instant now) {
        if (!merchantId.equals(this.merchantId)) {
            return Answer.UNKNOWN_SHOP;
        }
        if (!online) {
            return Answer.OFFLINE;
        }
        // Before the body is parsed. Until then it could be from anyone.
        if (!ShopSignatureCheck.isValid(secret, signature, body, now)) {
            return Answer.WRONG_SIGNATURE;
        }
        UUID eventId = eventId(body);
        Received earlier = received.remove(eventId);
        int times = earlier == null ? 1 : earlier.times() + 1;
        received.put(eventId, new Received(eventId, signature, now, times));
        if (received.size() > KEPT) {
            received.remove(received.keySet().iterator().next());
        }
        return Answer.ACCEPTED;
    }

    private UUID eventId(byte[] body) {
        try {
            return json.readValue(body, Event.class).id();
        } catch (JacksonException e) {
            throw new IllegalStateException("the ledger signed a body that isn't a webhook", e);
        }
    }
}
