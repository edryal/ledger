package org.codeberg.edryal.ledger.bookkeeping.application;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;

/** One of the platform's own accounts, e.g. {@code platform.holds.EUR}, and its current balance. */
public record SystemAccountLine(AccountId id, String code, SystemAccount account, Money balance) {
}
