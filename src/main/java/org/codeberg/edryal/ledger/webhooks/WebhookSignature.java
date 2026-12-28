package org.codeberg.edryal.ledger.webhooks;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs webhook bodies, so a merchant can check a request really comes from the platform and wasn't changed.
 *
 * <p>The header is {@code Ledger-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, t + "." + body)>}. HMAC
 * mixes the secret into the hash, so only someone with the secret can produce it. The timestamp is signed too, so a
 * receiver can refuse old requests that someone recorded and sends again (a replay).
 */
final class WebhookSignature {

    static final String HEADER = "Ledger-Signature";

    private WebhookSignature() {
    }

    /** The header value for {@code body}, signed at {@code timestamp} (seconds since 1970). */
    static String header(String secret, long timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signed = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
            return "t=%d,v1=%s".formatted(timestamp, HexFormat.of().formatHex(signed));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is always available in the JDK", e);
        }
    }
}
