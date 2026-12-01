package org.codeberg.edryal.ledger.payments;

import java.time.Instant;
import java.util.List;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.PostEntry;
import org.codeberg.edryal.ledger.bookkeeping.PostResult;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.Merchant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class PaymentService {

    private final Ledger ledger;
    private final PaymentRepository payments;

    PaymentService(Ledger ledger, PaymentRepository payments) {
        this.ledger = ledger;
        this.payments = payments;
    }

    /**
     * Reserves the amount in the holds account: Dr customer, Cr holds. If the customer can't afford it, the payment
     * is saved as {@code DECLINED} and nothing is posted.
     */
    Payment authorize(Merchant merchant, AccountId customerAccount, Money amount, String description) {
        if (!amount.currency().equals(merchant.currency())) {
            throw new CurrencyNotAcceptedException(merchant.currency(), amount.currency());
        }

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
        return payments.save(payment);
    }

    @Transactional(readOnly = true)
    Payment get(Merchant merchant, PaymentId id) {
        return payments.findByIdAndMerchantId(id.value(), merchant.id().value())
                .orElseThrow(() -> new PaymentNotFoundException(id));
    }
}
