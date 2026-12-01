package org.codeberg.edryal.ledger.merchants;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/** Creates API keys and the hashes that are stored instead of them. */
final class ApiKeys {

    private static final String PREFIX = "sk_test_";
    private static final int RANDOM_BYTES = 32;
    private static final int VISIBLE_CHARACTERS = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeys() {
    }

    /** A new random key, e.g. {@code sk_test_3q2-7wEe...}. */
    static String generate() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** The SHA-256 hash that is stored in the database. */
    static byte[] hash(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available in the JDK", e);
        }
    }

    /** The start of the key, safe to show in lists so a merchant can tell keys apart. */
    static String visiblePrefix(String key) {
        return key.substring(0, VISIBLE_CHARACTERS);
    }
}
