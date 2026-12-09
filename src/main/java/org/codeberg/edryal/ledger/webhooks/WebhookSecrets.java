package org.codeberg.edryal.ledger.webhooks;

import java.security.SecureRandom;
import java.util.Base64;

/** Creates the secrets that sign webhooks. */
final class WebhookSecrets {

    private static final String PREFIX = "whsec_";
    private static final int RANDOM_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private WebhookSecrets() {
    }

    /** A new random secret, e.g. {@code whsec_Jx3...}. 32 random bytes, so it can't be guessed. */
    static String generate() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
