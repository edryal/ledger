package org.codeberg.edryal.ledger.payments;

/** Where a payment is in its lifecycle. See the state diagram in docs/concepts.md. */
public enum PaymentStatus {

    /** Money is reserved in the holds account, waiting for capture or void. */
    AUTHORIZED,

    /** The customer didn't have enough money. Nothing was posted. Final. */
    DECLINED,

    /** The merchant was paid. Can still be refunded. */
    CAPTURED,

    /** The authorization was cancelled and the money went back. Final. */
    VOIDED,

    /** The authorization wasn't captured in time and the money went back. Final. */
    EXPIRED,

    /** Part of the captured amount was refunded. More refunds are possible. */
    PARTIALLY_REFUNDED,

    /** The whole captured amount was refunded. Final. */
    REFUNDED
}
