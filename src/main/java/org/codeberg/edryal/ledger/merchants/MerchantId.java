package org.codeberg.edryal.ledger.merchants;

import java.util.Objects;
import java.util.UUID;

public record MerchantId(UUID value) {

    public MerchantId {
        Objects.requireNonNull(value, "value must not be null");
    }

    public static MerchantId newId() {
        return new MerchantId(UUID.randomUUID());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
