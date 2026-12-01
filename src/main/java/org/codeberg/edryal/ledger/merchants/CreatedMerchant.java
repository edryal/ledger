package org.codeberg.edryal.ledger.merchants;

/** A new merchant and its first API key. The key is never available again after this. */
record CreatedMerchant(Merchant merchant, String apiKey) {
}
