package org.codeberg.edryal.ledger.bookkeeping;

import java.util.List;

/**
 * Thrown when an operation is given an account of the wrong kind, such as a payment charged to a platform system
 * account or to a merchant's balance.
 */
public class AccountNotAllowedException extends RuntimeException {

    public AccountNotAllowedException(AccountId id, String actualType, List<AccountType> allowed) {
        super("account %s is a %s account, allowed here: %s".formatted(id, actualType, allowed));
    }
}
