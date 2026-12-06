package org.codeberg.edryal.ledger.merchants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.MethodParameter;

/** How the {@code Authorization} header is read. No Spring, the directory is a stub that knows one key. */
class MerchantAuthenticationTest {

    private static final String KEY = "sk_test_valid";
    private static final Currency EUR = Currency.getInstance("EUR");

    private final Merchant shop = new Merchant(
            MerchantId.newId(),
            "Coffee Shop",
            EUR,
            new AccountId(UUID.randomUUID()),
            new FeeSchedule(140, Money.of(25, EUR)),
            Instant.parse("2026-12-01T00:00:00Z"));
    private final List<String> lookedUp = new ArrayList<>();
    private final MerchantAuthentication authentication = new MerchantAuthentication(new StubDirectory());

    @ParameterizedTest
    @ValueSource(
            strings = { "Bearer sk_test_valid", "bearer sk_test_valid", "BEARER sk_test_valid",
                    "Bearer   sk_test_valid  " })
    void aBearerTokenWithAKnownKeyFindsTheMerchant(String header) {
        assertThat(authentication.merchant(header)).isEqualTo(shop);
        assertThat(lookedUp).containsExactly(KEY);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = { "sk_test_valid", "Basic sk_test_valid", "Bearer", "Bearersk_test_valid",
                    "Token sk_test_valid" })
    void anythingButABearerTokenIsRefusedWithoutALookup(String header) {
        assertThatThrownBy(() -> authentication.merchant(header)).isInstanceOf(UnauthenticatedException.class)
                .hasMessage("a valid merchant API key is required: Authorization: Bearer sk_test_...");
        assertThat(lookedUp).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "Bearer sk_test_unknown", "Bearer ", "Bearer SK_TEST_VALID" })
    void anUnknownKeyIsRefused(String header) {
        assertThatThrownBy(() -> authentication.merchant(header)).isInstanceOf(UnauthenticatedException.class);
        assertThat(lookedUp).hasSize(1);
    }

    @Test
    void onlyMerchantParametersAreFilled() throws Exception {
        var method = Handlers.class.getDeclaredMethod("handle", Merchant.class, String.class, MerchantId.class);
        var merchant = new MethodParameter(method, 0);
        var text = new MethodParameter(method, 1);
        var id = new MethodParameter(method, 2);

        assertThat(authentication.supportsParameter(merchant)).isTrue();
        assertThat(authentication.supportsParameter(text)).isFalse();
        assertThat(authentication.supportsParameter(id)).isFalse();
    }

    static class Handlers {

        void handle(Merchant merchant, String text, MerchantId id) {
        }
    }

    private class StubDirectory implements MerchantDirectory {

        @Override
        public Merchant get(MerchantId id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Merchant> findByApiKey(String apiKey) {
            lookedUp.add(apiKey);
            return KEY.equals(apiKey) ? Optional.of(shop) : Optional.empty();
        }
    }
}
