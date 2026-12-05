package org.codeberg.edryal.ledger.payments;

import java.time.Instant;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.MerchantId;

/**
 * Something that happened to a payment. Published in the same transaction as the change, so an event exists only if
 * the change was committed.
 *
 * <p>Other modules listen with {@code @ApplicationModuleListener}. Spring Modulith stores each delivery in the
 * {@code event_publication} table first, so a listener that fails can be retried later (transactional outbox).
 */
public sealed interface PaymentEvent {

    PaymentId paymentId();

    MerchantId merchantId();

    /** When the change happened, the same instant the payment stores. */
    Instant occurredAt();

    /** The amount was reserved in the holds account. */
    record Authorized(
            PaymentId paymentId,
            MerchantId merchantId,
            AccountId customerAccount,
            Money amount,
            Money fee,
            Instant occurredAt) implements PaymentEvent {
    }

    /** The customer couldn't afford the payment. No money moved. */
    record Declined(
            PaymentId paymentId,
            MerchantId merchantId,
            AccountId customerAccount,
            Money amount,
            Instant occurredAt) implements PaymentEvent {
    }

    /** The merchant was paid the net, the platform the fee. */
    record Captured(PaymentId paymentId, MerchantId merchantId, Money amount, Money fee, Money net, Instant occurredAt)
            implements PaymentEvent {
    }

    /** The merchant cancelled the authorization and the amount went back to the customer. */
    record Voided(PaymentId paymentId, MerchantId merchantId, Money amount, Instant occurredAt)
            implements PaymentEvent {
    }

    /** The authorization wasn't captured in time and the amount went back to the customer. */
    record Expired(PaymentId paymentId, MerchantId merchantId, Money amount, Instant occurredAt)
            implements PaymentEvent {
    }

    /**
     * Part or all of the amount went back to the customer.
     *
     * @param amount        this refund
     * @param totalRefunded all refunds of the payment so far, this one included
     */
    record Refunded(
            PaymentId paymentId,
            MerchantId merchantId,
            RefundId refundId,
            Money amount,
            Money totalRefunded,
            Instant occurredAt) implements PaymentEvent {
    }
}
