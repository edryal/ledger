package org.codeberg.edryal.ledger.merchants;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

import org.codeberg.edryal.ledger.common.Money;

/**
 * What a merchant pays per payment: a percentage of the amount plus a fixed part.
 *
 * @param basisPoints the percentage in hundredths of a percent, e.g. {@code 140} for 1.4%
 * @param fixed       the fixed part, in the merchant's currency
 */
public record FeeSchedule(int basisPoints, Money fixed) {

    private static final int BASIS_POINTS_PER_WHOLE = 10_000;

    public FeeSchedule {
        Objects.requireNonNull(fixed, "fixed must not be null");
        if (basisPoints < 0 || basisPoints > BASIS_POINTS_PER_WHOLE) {
            throw new IllegalArgumentException("basisPoints must be between 0 and 10000: " + basisPoints);
        }

        if (fixed.isNegative()) {
            throw new IllegalArgumentException("fixed fee must not be negative: " + fixed);
        }
    }

    /**
     * The fee for a payment of {@code amount}: the percentage, rounded {@code HALF_EVEN} to whole minor units, plus
     * the fixed part.
     *
     * @throws IllegalArgumentException if {@code amount} is in another currency than the fixed part
     */
    public Money feeFor(Money amount) {
        BigDecimal exact = BigDecimal.valueOf(amount.minorUnits())
                .multiply(BigDecimal.valueOf(basisPoints))
                .movePointLeft(4);
        long percentage = exact.setScale(0, RoundingMode.HALF_EVEN).longValueExact();
        return Money.of(percentage, amount.currency()).plus(fixed);
    }
}
