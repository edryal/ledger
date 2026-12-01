package org.codeberg.edryal.ledger.payments;

/** The sum of payment amounts in one currency, in minor units. */
record CurrencyTotal(String currency, Long total) {
}
