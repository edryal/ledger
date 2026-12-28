package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WebhookSignatureTest {

    private static final String SECRET = "whsec_test_secret";
    private static final String BODY = "{\"id\":\"abc\",\"type\":\"payment.captured\"}";

    // Computed independently with Python: hmac.new(secret, b"1764000000." + body, hashlib.sha256).hexdigest()
    @Test
    void matchesAReferenceHmac() {
        assertThat(WebhookSignature.header(SECRET, 1764000000L, BODY))
                .isEqualTo("t=1764000000,v1=cf417b3b96e82dd684687c21a3427689f6ba52849028fc4bde38aa8a5403c2cf");
    }

    @Test
    void anyChangeGivesAnotherSignature() {
        String original = WebhookSignature.header(SECRET, 1764000000L, BODY);

        assertThat(WebhookSignature.header(SECRET, 1764000000L, BODY.replace("abc", "abd"))).isNotEqualTo(original);
        assertThat(WebhookSignature.header("whsec_other", 1764000000L, BODY)).isNotEqualTo(original);
        assertThat(signaturePart(WebhookSignature.header(SECRET, 1764000001L, BODY)))
                .isNotEqualTo(signaturePart(original));
    }

    @Test
    void theSameInputAlwaysGivesTheSameSignature() {
        assertThat(WebhookSignature.header(SECRET, 1764000000L, BODY))
                .isEqualTo(WebhookSignature.header(SECRET, 1764000000L, BODY));
    }

    private static String signaturePart(String header) {
        return header.substring(header.indexOf(",v1=") + 4);
    }
}
