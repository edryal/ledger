package org.codeberg.edryal.ledger.payments;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * A merchant charging a customer: authorize, then capture or void, then optionally refund.
 *
 * <p>Unlike ledger entries, a payment changes over time, so it's a mutable class stored with JPA. Every change goes
 * through a method that checks the current status first. {@code @Version} makes two concurrent changes to the same
 * payment fail instead of overwriting each other.
 */
@Entity
@Table(name = "payments")
class Payment {

    static final Duration AUTHORIZATION_LIFETIME = Duration.ofDays(7);

    @Id
    private UUID id;

    private UUID merchantId;
    private UUID customerAccountId;
    private long amount;

    // CHAR(3) in the table.
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    private String currency;

    private long fee;
    private long refundedAmount;
    private String description;

    @Enumerated(EnumType.STRING)
    private PaymentStatus status;

    // Null until the first save.
    @Version
    private Long version;

    private Instant createdAt;
    private Instant expiresAt;
    private Instant updatedAt;

    // Saved and loaded with the payment. Loaded lazily, the first time the list is used.
    @OneToMany(cascade = CascadeType.ALL)
    @JoinColumn(name = "payment_id", nullable = false, updatable = false)
    @OrderBy("number")
    private List<Refund> refunds = new ArrayList<>();

    protected Payment() {
    }

    private Payment(
            PaymentId id,
            MerchantId merchantId,
            AccountId customerAccount,
            Money amount,
            Money fee,
            String description,
            PaymentStatus status,
            Instant now) {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(merchantId, "merchantId must not be null");
        Objects.requireNonNull(customerAccount, "customerAccount must not be null");

        if (!amount.isPositive()) {
            throw new IllegalArgumentException("amount must be positive: " + amount);
        }

        if (!amount.minus(fee).isPositive()) {
            throw new AmountBelowFeeException(amount, fee);
        }

        Instant createdAt = now.truncatedTo(ChronoUnit.MICROS);
        this.id = id.value();
        this.merchantId = merchantId.value();
        this.customerAccountId = customerAccount.value();
        this.amount = amount.minorUnits();
        this.currency = amount.currency().getCurrencyCode();
        this.fee = fee.minorUnits();
        this.refundedAmount = 0;
        this.description = description;
        this.status = status;
        this.createdAt = createdAt;
        this.expiresAt = createdAt.plus(AUTHORIZATION_LIFETIME);
        this.updatedAt = createdAt;
    }

    /** A payment whose money was reserved in the holds account. */
    static Payment authorized(
            PaymentId id,
            MerchantId merchantId,
            AccountId customerAccount,
            Money amount,
            Money fee,
            String description,
            Instant now) {
        return new Payment(id, merchantId, customerAccount, amount, fee, description, PaymentStatus.AUTHORIZED, now);
    }

    /** A payment the customer couldn't afford. It's still saved, so the merchant can look it up. */
    static Payment declined(
            PaymentId id,
            MerchantId merchantId,
            AccountId customerAccount,
            Money amount,
            Money fee,
            String description,
            Instant now) {
        return new Payment(id, merchantId, customerAccount, amount, fee, description, PaymentStatus.DECLINED, now);
    }

    /**
     * @throws AuthorizationExpiredException from {@code expiresAt} on, the same instant {@link #expire} allows. Voiding
     *                                       is still allowed then, it gives the money back like expiring does.
     */
    void capture(Instant now) {
        requireStatus("capture", PaymentStatus.AUTHORIZED);
        if (!now.isBefore(expiresAt)) {
            throw new AuthorizationExpiredException(id(), expiresAt);
        }
        changeStatus(PaymentStatus.CAPTURED, now);
    }

    void voidAuthorization(Instant now) {
        requireStatus("void", PaymentStatus.AUTHORIZED);
        changeStatus(PaymentStatus.VOIDED, now);
    }

    void expire(Instant now) {
        requireStatus("expire", PaymentStatus.AUTHORIZED);
        if (now.isBefore(expiresAt)) {
            throw new IllegalStateException("payment %s expires at %s, not yet".formatted(id, expiresAt));
        }
        changeStatus(PaymentStatus.EXPIRED, now);
    }

    /** Gives back part or all of the amount. The fee is not returned, the merchant pays it. */
    Refund refund(Money refund, Instant now) {
        requireStatus("refund", PaymentStatus.CAPTURED, PaymentStatus.PARTIALLY_REFUNDED);
        if (!refund.currency().equals(amount().currency())) {
            throw new CurrencyNotAcceptedException(amount().currency(), refund.currency());
        }
        if (!refund.isPositive()) {
            throw new IllegalArgumentException("refund must be positive: " + refund);
        }

        Money refundable = refundable();
        if (refund.minus(refundable).isPositive()) {
            throw new RefundExceedsCapturedException(id(), refund, refundable);
        }

        var created = new Refund(RefundId.newId(), refunds.size() + 1, refund, now);
        refunds.add(created);
        refundedAmount = Math.addExact(refundedAmount, refund.minorUnits());
        boolean fullyRefunded = refundedAmount == amount;
        changeStatus(fullyRefunded ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED, now);
        return created;
    }

    private void requireStatus(String action, PaymentStatus... allowed) {
        for (PaymentStatus candidate : allowed) {
            if (status == candidate) {
                return;
            }
        }
        throw new InvalidStateTransitionException(id(), status, action);
    }

    private void changeStatus(PaymentStatus newStatus, Instant now) {
        status = newStatus;
        updatedAt = now.truncatedTo(ChronoUnit.MICROS);
    }

    PaymentId id() {
        return new PaymentId(id);
    }

    MerchantId merchantId() {
        return new MerchantId(merchantId);
    }

    AccountId customerAccount() {
        return new AccountId(customerAccountId);
    }

    Money amount() {
        return Money.of(amount, Currency.getInstance(currency));
    }

    Money fee() {
        return Money.of(fee, Currency.getInstance(currency));
    }

    /** What the merchant receives on capture: the amount minus the fee. */
    Money net() {
        return amount().minus(fee());
    }

    Money refunded() {
        return Money.of(refundedAmount, Currency.getInstance(currency));
    }

    /** How much can still be refunded. Refunds come out of the full amount, the fee is not returned. */
    Money refundable() {
        return amount().minus(refunded());
    }

    /** The refunds so far, oldest first. */
    List<Refund> refunds() {
        return List.copyOf(refunds);
    }

    String description() {
        return description;
    }

    PaymentStatus status() {
        return status;
    }

    Long version() {
        return version;
    }

    Instant createdAt() {
        return createdAt;
    }

    Instant expiresAt() {
        return expiresAt;
    }

    Instant updatedAt() {
        return updatedAt;
    }
}
