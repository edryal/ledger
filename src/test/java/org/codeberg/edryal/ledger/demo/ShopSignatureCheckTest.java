package org.codeberg.edryal.ledger.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ShopSignatureCheckTest {

    private static final String SECRET = "whsec_demo";
    private static final byte[] BODY = "{\"name\":\"Café\"}".getBytes(StandardCharsets.UTF_8);
    private static final long SIGNED_AT = 1765015500;
    // Calculated with Python's hmac module, so a mistake here can't be the same one as in the code.
    private static final String HMAC = "b31ac16d378868635239e04787be93c678ac2b94d645835060919779213ef5e6";
    private static final String HEADER = "t=" + SIGNED_AT + ",v1=" + HMAC;
    private static final Instant NOW = Instant.ofEpochSecond(SIGNED_AT);

    @Test
    void aCorrectSignatureIsValid() {
        assertThat(ShopSignatureCheck.isValid(SECRET, HEADER, BODY, NOW)).isTrue();
    }

    @Test
    void anotherSecretOrBodyIsNot() {
        byte[] changed = "{\"name\":\"Cafe\"}".getBytes(StandardCharsets.UTF_8);

        assertThat(ShopSignatureCheck.isValid("whsec_other", HEADER, BODY, NOW)).isFalse();
        assertThat(ShopSignatureCheck.isValid(SECRET, HEADER, changed, NOW)).isFalse();
        assertThat(ShopSignatureCheck.isValid(SECRET, HEADER, new byte[0], NOW)).isFalse();
    }

    // The time is part of what's signed, so an old webhook can't be made young again.
    @Test
    void changingTheTimeBreaksTheSignature() {
        String later = "t=" + (SIGNED_AT + 1) + ",v1=" + HMAC;

        assertThat(ShopSignatureCheck.isValid(SECRET, later, BODY, NOW)).isFalse();
    }

    @Test
    void aSignatureIsValidForFiveMinutes() {
        assertThat(ShopSignatureCheck.isValid(SECRET, HEADER, BODY, NOW.plusSeconds(300))).isTrue();
        assertThat(ShopSignatureCheck.isValid(SECRET, HEADER, BODY, NOW.plusSeconds(301))).isFalse();
        // The other clock can be a bit ahead.
        assertThat(ShopSignatureCheck.isValid(SECRET, HEADER, BODY, NOW.minusSeconds(300))).isTrue();
        assertThat(ShopSignatureCheck.isValid(SECRET, HEADER, BODY, NOW.minusSeconds(301))).isFalse();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = { "", "t=1765015500", "v1=" + HMAC, "t=,v1=" + HMAC, "t=1765015500,v1=abc", "t=1765015500,v1=",
                    "t=99999999999999999999,v1=" + HMAC, "t=1765015500,v1=" + HMAC + "00", " t=1765015500,v1=" + HMAC })
    void malformedHeadersAreNotValid(String header) {
        assertThat(ShopSignatureCheck.isValid(SECRET, header, BODY, NOW)).isFalse();
    }
}
