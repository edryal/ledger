package org.codeberg.edryal.ledger.demo;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Checks a webhook's signature the way a merchant would. It's written from the description in {@code docs/api.md} and
 * shares no code with the {@code webhooks} module, so it also shows that the description is enough.
 */
final class ShopSignatureCheck {

    /** Older requests are refused, so someone who recorded one can't send it again later. */
    static final Duration TOLERANCE = Duration.ofMinutes(5);

    private static final Pattern HEADER = Pattern.compile("t=(\\d{1,12}),v1=([0-9a-f]{64})");

    private ShopSignatureCheck() {
    }

    /**
     * @param header the {@code Ledger-Signature} header, or null if there was none
     * @param body   the bytes as they arrived, because parsing and writing JSON again could change them
     */
    static boolean isValid(String secret, String header, byte[] body, Instant now) {
        Matcher matcher = HEADER.matcher(header == null ? "" : header);
        if (!matcher.matches()) {
            return false;
        }
        Instant signedAt = Instant.ofEpochSecond(Long.parseLong(matcher.group(1)));
        if (Duration.between(signedAt, now).abs().compareTo(TOLERANCE) > 0) {
            return false;
        }
        byte[] expected = hmac(secret, matcher.group(1) + ".", body);
        byte[] actual = HexFormat.of().parseHex(matcher.group(2));
        // Takes equally long wherever the first difference is, so the time doesn't help someone guessing.
        return MessageDigest.isEqual(expected, actual);
    }

    private static byte[] hmac(String secret, String prefix, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(prefix.getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is always available in the JDK", e);
        }
    }
}
