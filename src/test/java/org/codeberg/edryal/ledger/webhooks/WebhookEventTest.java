package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.codeberg.edryal.ledger.payments.PaymentEvent;
import org.codeberg.edryal.ledger.payments.PaymentId;
import org.codeberg.edryal.ledger.payments.RefundId;
import org.junit.jupiter.api.Test;

class WebhookEventTest {

    private static final Currency EUR = Currency.getInstance("EUR");
    private static final PaymentId PAYMENT = new PaymentId(UUID.fromString("77d5e98c-0000-4000-8000-000000000001"));
    private static final MerchantId MERCHANT = new MerchantId(UUID.randomUUID());
    private static final AccountId CUSTOMER = new AccountId(UUID.randomUUID());
    private static final Instant AT = Instant.parse("2026-12-06T10:00:00.123456Z");

    @Test
    void authorized() {
        var event = new PaymentEvent.Authorized(PAYMENT, MERCHANT, CUSTOMER, eur(2599), eur(61), AT);

        assertThat(WebhookEvent.from(event)).isEqualTo(
                new WebhookEvent(
                        MERCHANT,
                        "payment:77d5e98c-0000-4000-8000-000000000001:authorized",
                        "payment.authorized",
                        AT,
                        new WebhookEvent.Authorized(PAYMENT.value(), CUSTOMER.value(), body(2599), body(61))));
    }

    @Test
    void declined() {
        var event = new PaymentEvent.Declined(PAYMENT, MERCHANT, CUSTOMER, eur(2599), AT);

        assertThat(WebhookEvent.from(event)).isEqualTo(
                new WebhookEvent(
                        MERCHANT,
                        "payment:77d5e98c-0000-4000-8000-000000000001:declined",
                        "payment.declined",
                        AT,
                        new WebhookEvent.Declined(PAYMENT.value(), CUSTOMER.value(), body(2599))));
    }

    @Test
    void captured() {
        var event = new PaymentEvent.Captured(PAYMENT, MERCHANT, eur(2599), eur(61), eur(2538), AT);

        assertThat(WebhookEvent.from(event)).isEqualTo(
                new WebhookEvent(
                        MERCHANT,
                        "payment:77d5e98c-0000-4000-8000-000000000001:captured",
                        "payment.captured",
                        AT,
                        new WebhookEvent.Captured(PAYMENT.value(), body(2599), body(61), body(2538))));
    }

    @Test
    void voided() {
        var event = new PaymentEvent.Voided(PAYMENT, MERCHANT, eur(2599), AT);

        assertThat(WebhookEvent.from(event)).isEqualTo(
                new WebhookEvent(
                        MERCHANT,
                        "payment:77d5e98c-0000-4000-8000-000000000001:voided",
                        "payment.voided",
                        AT,
                        new WebhookEvent.Released(PAYMENT.value(), body(2599))));
    }

    @Test
    void expired() {
        var event = new PaymentEvent.Expired(PAYMENT, MERCHANT, eur(2599), AT);

        assertThat(WebhookEvent.from(event)).isEqualTo(
                new WebhookEvent(
                        MERCHANT,
                        "payment:77d5e98c-0000-4000-8000-000000000001:expired",
                        "payment.expired",
                        AT,
                        new WebhookEvent.Released(PAYMENT.value(), body(2599))));
    }

    @Test
    void eachRefundHasItsOwnKey() {
        var refundId = new RefundId(UUID.fromString("fa25e000-0000-4000-8000-000000000002"));
        var event = new PaymentEvent.Refunded(PAYMENT, MERCHANT, refundId, eur(1000), eur(1500), AT);

        assertThat(WebhookEvent.from(event)).isEqualTo(
                new WebhookEvent(
                        MERCHANT,
                        "payment:77d5e98c-0000-4000-8000-000000000001:refunded:fa25e000-0000-4000-8000-000000000002",
                        "payment.refunded",
                        AT,
                        new WebhookEvent.Refunded(PAYMENT.value(), refundId.value(), body(1000), body(1500))));
    }

    private static Money eur(long cents) {
        return Money.of(cents, EUR);
    }

    private static MoneyBody body(long cents) {
        return new MoneyBody(cents, EUR);
    }
}
