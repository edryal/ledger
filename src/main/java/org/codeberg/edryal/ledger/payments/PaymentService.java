package org.codeberg.edryal.ledger.payments;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.PostEntry;
import org.codeberg.edryal.ledger.bookkeeping.PostResult;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.Merchant;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves a payment through its states and books the money for each step.
 *
 * <p>Capture, void and refund first change the payment and flush it, then post. The flush runs the
 * {@code UPDATE ... WHERE version = ?} right away, so if another request changed the payment in the meantime, this
 * one fails before any money moves.
 *
 * <p>Every change publishes a {@link PaymentEvent} once its money has moved. The event is part of the transaction: if
 * the request fails later, it rolls back with everything else and no listener sees it.
 */
@Service
@Transactional
class PaymentService {

    private final Ledger ledger;
    private final PaymentRepository payments;
    private final ApplicationEventPublisher events;

    PaymentService(Ledger ledger, PaymentRepository payments, ApplicationEventPublisher events) {
        this.ledger = ledger;
        this.payments = payments;
        this.events = events;
    }

    /**
     * Reserves the amount in the holds account: Dr customer, Cr holds. If the customer can't afford it, the payment
     * is saved as {@code DECLINED} and nothing is posted.
     */
    Payment authorize(Merchant merchant, AccountId customerAccount, Money amount, String description) {
        if (!amount.currency().equals(merchant.currency())) {
            throw new CurrencyNotAcceptedException(merchant.currency(), amount.currency());
        }

        // Only customers pay. Without this a merchant could charge the platform's cash account and create money.
        ledger.requireType(customerAccount, AccountType.CUSTOMER_WALLET);

        PaymentId id = PaymentId.newId();
        Money fee = merchant.feeSchedule().feeFor(amount);
        Instant now = Instant.now();

        // Built first so the amount and fee are validated before anything is posted.
        Payment authorized = Payment.authorized(id, merchant.id(), customerAccount, amount, fee, description, now);

        AccountId holds = ledger.systemAccount(SystemAccount.HOLDS, amount.currency());
        var entry = new PostEntry(
                "payment:" + id + ":authorize",
                description,
                List.of(Posting.debit(customerAccount, amount), Posting.credit(holds, amount)));

        Payment payment = switch (ledger.post(entry)) {
            case PostResult.Posted posted -> authorized;
            case PostResult.Rejected rejected -> Payment
                    .declined(id, merchant.id(), customerAccount, amount, fee, description, now);
        };
        payments.save(payment);
        events.publishEvent(authorizedOrDeclined(payment));
        return payment;
    }

    private static PaymentEvent authorizedOrDeclined(Payment payment) {
        if (payment.status() == PaymentStatus.DECLINED) {
            return new PaymentEvent.Declined(
                    payment.id(),
                    payment.merchantId(),
                    payment.customerAccount(),
                    payment.amount(),
                    payment.createdAt());
        }
        return new PaymentEvent.Authorized(
                payment.id(),
                payment.merchantId(),
                payment.customerAccount(),
                payment.amount(),
                payment.fee(),
                payment.createdAt());
    }

    /**
     * Pays the merchant: Dr holds the amount, Cr merchant balance the net, Cr platform fees the fee. A zero fee gets
     * no posting, because postings must be positive.
     */
    Payment capture(Merchant merchant, PaymentId id) {
        Payment payment = find(merchant, id);
        payment.capture(Instant.now());
        payments.flush();

        Money amount = payment.amount();
        AccountId holds = ledger.systemAccount(SystemAccount.HOLDS, amount.currency());
        List<Posting> postings = new ArrayList<>();
        postings.add(Posting.debit(holds, amount));
        postings.add(Posting.credit(merchant.balanceAccount(), payment.net()));
        if (payment.fee().isPositive()) {
            AccountId fees = ledger.systemAccount(SystemAccount.FEES, amount.currency());
            postings.add(Posting.credit(fees, payment.fee()));
        }

        postAlwaysAccepted(new PostEntry("payment:" + id + ":capture", payment.description(), postings));
        PaymentEvent.Captured event = new PaymentEvent.Captured(
                payment.id(),
                payment.merchantId(),
                amount,
                payment.fee(),
                payment.net(),
                payment.updatedAt());
        events.publishEvent(event);
        return payment;
    }

    /** Cancels the authorization and gives the money back: Dr holds, Cr customer. */
    Payment voidAuthorization(Merchant merchant, PaymentId id) {
        Payment payment = find(merchant, id);
        payment.voidAuthorization(Instant.now());
        payments.flush();

        releaseHold(payment, "void");
        var voided = new PaymentEvent.Voided(payment.id(), payment.merchantId(), payment.amount(), payment.updatedAt());
        events.publishEvent(voided);
        return payment;
    }

    /**
     * Expires an authorization whose time is up and gives the money back: Dr holds, Cr customer. Called by
     * {@link AuthorizationExpiry}, not by merchants.
     *
     * @throws InvalidStateTransitionException if the payment isn't {@code AUTHORIZED} anymore
     * @throws IllegalStateException           if the payment's time isn't up at {@code now}
     */
    Payment expire(PaymentId id, Instant now) {
        Payment payment = payments.findById(id.value()).orElseThrow(() -> new PaymentNotFoundException(id));
        payment.expire(now);
        payments.flush();

        releaseHold(payment, "expire");
        var expired = new PaymentEvent.Expired(
                payment.id(),
                payment.merchantId(),
                payment.amount(),
                payment.updatedAt());
        events.publishEvent(expired);
        return payment;
    }

    // Void and expire both give the held amount back to the customer.
    private void releaseHold(Payment payment, String action) {
        Money amount = payment.amount();
        AccountId holds = ledger.systemAccount(SystemAccount.HOLDS, amount.currency());
        var entry = new PostEntry(
                "payment:" + payment.id() + ":" + action,
                payment.description(),
                List.of(Posting.debit(holds, amount), Posting.credit(payment.customerAccount(), amount)));
        postAlwaysAccepted(entry);
    }

    // Capture, void and expire take money out of holds, which always contains it while the payment is AUTHORIZED.
    // A rejection would mean the books are already wrong.
    private void postAlwaysAccepted(PostEntry entry) {
        switch (ledger.post(entry)) {
            case PostResult.Posted posted -> {
            }
            case PostResult.Rejected rejected -> throw new IllegalStateException(
                    "%s was rejected: %s on %s".formatted(entry.reference(), rejected.reason(), rejected.accountId()));
        }
    }

    /**
     * Gives money back to the customer: Dr merchant balance, Cr customer. The fee is not returned, so the merchant
     * needs the full refund amount in its balance.
     *
     * @throws InsufficientFundsException if the merchant's balance doesn't cover the refund
     */
    Refund refund(Merchant merchant, PaymentId id, Money amount) {
        Payment payment = find(merchant, id);
        Refund refund = payment.refund(amount, Instant.now());
        payments.flush();

        List<Posting> postings = List.of(
                Posting.debit(merchant.balanceAccount(), amount),
                Posting.credit(payment.customerAccount(), amount));
        var entry = new PostEntry("payment:" + id + ":refund:" + refund.number(), payment.description(), postings);

        return switch (ledger.post(entry)) {
            case PostResult.Posted posted -> {
                PaymentEvent.Refunded event = new PaymentEvent.Refunded(
                        payment.id(),
                        payment.merchantId(),
                        refund.id(),
                        amount,
                        payment.refunded(),
                        refund.createdAt());
                events.publishEvent(event);
                yield refund;
            }
            case PostResult.Rejected rejected -> {
                Money available = ledger.balanceOf(rejected.accountId());
                throw new InsufficientFundsException(rejected.accountId(), available, amount);
            }
        };
    }

    @Transactional(readOnly = true)
    Payment get(Merchant merchant, PaymentId id) {
        return find(merchant, id);
    }

    /** The payment's refunds, oldest first. Read inside the transaction, because they are loaded lazily. */
    @Transactional(readOnly = true)
    List<Refund> refunds(Merchant merchant, PaymentId id) {
        return find(merchant, id).refunds();
    }

    private Payment find(Merchant merchant, PaymentId id) {
        return payments.findByIdAndMerchantId(id.value(), merchant.id().value())
                .orElseThrow(() -> new PaymentNotFoundException(id));
    }
}
