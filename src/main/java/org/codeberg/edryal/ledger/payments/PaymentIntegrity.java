package org.codeberg.edryal.ledger.payments;

import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Checks that each holds account contains exactly the money of the open authorizations. */
@Service
class PaymentIntegrity {

    private final Ledger ledger;
    private final PaymentRepository payments;

    PaymentIntegrity(Ledger ledger, PaymentRepository payments) {
        this.ledger = ledger;
        this.payments = payments;
    }

    /** All problems found, empty if holds match. Runs on one consistent snapshot of the database. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    List<String> check() {
        Map<String, Long> authorized = payments.sumAuthorizedByCurrency()
                .stream()
                .collect(Collectors.toMap(CurrencyTotal::currency, CurrencyTotal::total));

        List<String> problems = new ArrayList<>();
        for (Currency currency : ledger.supportedCurrencies()) {
            AccountId holds = ledger.systemAccount(SystemAccount.HOLDS, currency);
            Money held = ledger.balanceOf(holds);
            Money expected = Money.of(authorized.getOrDefault(currency.getCurrencyCode(), 0L), currency);
            if (!held.equals(expected)) {
                problems.add("holds %s is %s but open authorizations total %s".formatted(currency, held, expected));
            }
        }
        return problems;
    }
}
