package org.codeberg.edryal.ledger.bookkeeping;

import java.util.Currency;
import java.util.Set;

import org.codeberg.edryal.ledger.common.Money;

/** The public API of the bookkeeping module. Other modules use this, never the internals. */
public interface Ledger {

    /**
     * Opens an account with a zero balance.
     *
     * @return the ID of the new account
     * @throws UnsupportedCurrencyException if the platform has no system accounts in this currency
     */
    AccountId open(OpenAccount command);

    /**
     * The current balance of an account, oriented to its normal side.
     *
     * @throws AccountNotFoundException if the account doesn't exist
     */
    Money balanceOf(AccountId id);

    /**
     * The ID of a system account.
     *
     * @throws UnsupportedCurrencyException if there is no such account for this currency
     */
    AccountId systemAccount(SystemAccount account, Currency currency);

    /**
     * Posts a journal entry and updates the balances of all accounts involved, atomically.
     *
     * <p>Returns {@link PostResult.Rejected} without writing anything if an account would go below zero.
     *
     * @throws AccountNotFoundException    if a posting refers to an unknown account
     * @throws DuplicateReferenceException if an entry with the same reference already exists
     * @throws CurrencyMismatchException   if a posting's currency differs from its account's
     */
    PostResult post(PostEntry command);

    /** The currencies the platform has system accounts for. */
    Set<Currency> supportedCurrencies();
}
