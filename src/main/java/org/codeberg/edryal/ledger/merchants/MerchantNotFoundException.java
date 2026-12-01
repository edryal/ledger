package org.codeberg.edryal.ledger.merchants;

public class MerchantNotFoundException extends RuntimeException {

    public MerchantNotFoundException(MerchantId id) {
        super("merchant not found: " + id);
    }
}
