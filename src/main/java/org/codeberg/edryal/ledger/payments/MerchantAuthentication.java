package org.codeberg.edryal.ledger.payments;

import org.codeberg.edryal.ledger.merchants.Merchant;
import org.codeberg.edryal.ledger.merchants.MerchantDirectory;
import org.springframework.stereotype.Component;

/**
 * Finds the merchant behind an {@code Authorization: Bearer <api key>} header.
 *
 * <p>Temporary: in M5 this moves into a Spring Security filter, and controllers get the merchant from there.
 */
@Component
class MerchantAuthentication {

    private static final String BEARER = "Bearer ";

    private final MerchantDirectory merchants;

    MerchantAuthentication(MerchantDirectory merchants) {
        this.merchants = merchants;
    }

    /** @throws UnauthenticatedException if the header is missing or the key is unknown */
    Merchant merchant(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER)) {
            throw new UnauthenticatedException();
        }
        String apiKey = authorizationHeader.substring(BEARER.length()).trim();
        return merchants.findByApiKey(apiKey).orElseThrow(UnauthenticatedException::new);
    }
}
