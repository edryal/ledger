package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;
import java.util.UUID;

import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.codeberg.edryal.ledger.payments.PaymentEvent;

/**
 * A payment event as merchants see it in a webhook.
 *
 * @param key  unique per event, e.g. {@code payment:<id>:captured}, like the ledger's references
 * @param type what happened, e.g. {@code payment.captured}
 * @param data the JSON {@code data} object, one record per type
 */
record WebhookEvent(MerchantId merchantId, String key, String type, Instant occurredAt, Object data) {

    record Authorized(UUID paymentId, UUID customerAccountId, MoneyBody amount, MoneyBody fee) {
    }

    record Declined(UUID paymentId, UUID customerAccountId, MoneyBody amount) {
    }

    record Captured(UUID paymentId, MoneyBody amount, MoneyBody fee, MoneyBody net) {
    }

    /** Voided or expired: the amount went back to the customer. */
    record Released(UUID paymentId, MoneyBody amount) {
    }

    record Refunded(UUID paymentId, UUID refundId, MoneyBody amount, MoneyBody totalRefunded) {
    }

    /** The exhaustive {@code switch} fails to compile when payments adds an event type, so none can be missed. */
    static WebhookEvent from(PaymentEvent event) {
        UUID paymentId = event.paymentId().value();
        String prefix = "payment:" + paymentId + ":";

        return switch (event) {
            case PaymentEvent.Authorized authorized -> new WebhookEvent(
                    event.merchantId(),
                    prefix + "authorized",
                    "payment.authorized",
                    event.occurredAt(),
                    new Authorized(
                            paymentId,
                            authorized.customerAccount().value(),
                            MoneyBody.from(authorized.amount()),
                            MoneyBody.from(authorized.fee())));
            case PaymentEvent.Declined declined -> new WebhookEvent(
                    event.merchantId(),
                    prefix + "declined",
                    "payment.declined",
                    event.occurredAt(),
                    new Declined(paymentId, declined.customerAccount().value(), MoneyBody.from(declined.amount())));
            case PaymentEvent.Captured captured -> new WebhookEvent(
                    event.merchantId(),
                    prefix + "captured",
                    "payment.captured",
                    event.occurredAt(),
                    new Captured(
                            paymentId,
                            MoneyBody.from(captured.amount()),
                            MoneyBody.from(captured.fee()),
                            MoneyBody.from(captured.net())));
            case PaymentEvent.Voided voided -> new WebhookEvent(
                    event.merchantId(),
                    prefix + "voided",
                    "payment.voided",
                    event.occurredAt(),
                    new Released(paymentId, MoneyBody.from(voided.amount())));
            case PaymentEvent.Expired expired -> new WebhookEvent(
                    event.merchantId(),
                    prefix + "expired",
                    "payment.expired",
                    event.occurredAt(),
                    new Released(paymentId, MoneyBody.from(expired.amount())));
            case PaymentEvent.Refunded refunded -> new WebhookEvent(
                    event.merchantId(),
                    prefix + "refunded:" + refunded.refundId().value(),
                    "payment.refunded",
                    event.occurredAt(),
                    new Refunded(
                            paymentId,
                            refunded.refundId().value(),
                            MoneyBody.from(refunded.amount()),
                            MoneyBody.from(refunded.totalRefunded())));
        };
    }
}
