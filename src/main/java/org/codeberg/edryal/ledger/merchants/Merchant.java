package org.codeberg.edryal.ledger.merchants;

import java.time.Instant;
import java.util.Currency;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;

/**
 * A shop that takes payments.
 *
 * @param balanceAccount the ledger account where captured payments end up
 */
public record Merchant(
        MerchantId id,
        String name,
        Currency currency,
        AccountId balanceAccount,
        FeeSchedule feeSchedule,
        Instant createdAt) {
}
