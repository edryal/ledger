package org.codeberg.edryal.ledger.payments;

import java.util.Currency;

/** Thrown when a payment is in another currency than the merchant takes. */
class CurrencyNotAcceptedException extends RuntimeException {

    CurrencyNotAcceptedException(Currency merchantCurrency, Currency paymentCurrency) {
        super("merchant takes %s, not %s".formatted(merchantCurrency, paymentCurrency));
    }
}
