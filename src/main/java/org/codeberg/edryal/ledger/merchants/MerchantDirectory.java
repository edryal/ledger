package org.codeberg.edryal.ledger.merchants;

import java.util.Optional;

/** The public API of the merchants module. */
public interface MerchantDirectory {

    /** @throws MerchantNotFoundException if the merchant doesn't exist */
    Merchant get(MerchantId id);

    /** The merchant an API key belongs to, or empty if the key is unknown or revoked. */
    Optional<Merchant> findByApiKey(String apiKey);
}
