package org.codeberg.edryal.ledger.payments;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.UUID;

import org.codeberg.edryal.ledger.common.Money;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Money given back to the customer from a captured payment. Never changes once created.
 *
 * <p>Only {@link Payment#refund} creates refunds, so the payment can check that they never add up to more than its
 * amount. They are saved together with the payment.
 */
@Entity
@Table(name = "payment_refunds")
class Refund {

    @Id
    private UUID id;

    private int number;
    private long amount;

    // CHAR(3) in the table.
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    private String currency;

    private Instant createdAt;

    protected Refund() {
    }

    Refund(RefundId id, int number, Money amount, Instant now) {
        this.id = id.value();
        this.number = number;
        this.amount = amount.minorUnits();
        this.currency = amount.currency().getCurrencyCode();
        this.createdAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    RefundId id() {
        return new RefundId(id);
    }

    /** 1 for the payment's first refund, 2 for the second, and so on. */
    int number() {
        return number;
    }

    Money amount() {
        return Money.of(amount, Currency.getInstance(currency));
    }

    Instant createdAt() {
        return createdAt;
    }
}
