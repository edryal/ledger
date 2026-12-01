package org.codeberg.edryal.ledger.merchants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.codeberg.edryal.ledger.common.Money;
import org.junit.jupiter.api.Test;

class FeeScheduleTest {

    // 1.4% + 0.25 EUR, the Coffee Shop from docs/concepts.md
    private final FeeSchedule coffeeShop = new FeeSchedule(140, Money.of(25, "EUR"));

    @Test
    void addsRoundedPercentageAndFixedPart() {
        // 2599 * 1.4% = 36.386 -> 36, + 25 = 61
        assertThat(coffeeShop.feeFor(Money.of(2599, "EUR"))).isEqualTo(Money.of(61, "EUR"));
    }

    @Test
    void roundsExactHalvesToTheEvenNeighbour() {
        // 1250 * 1.4% = 17.5 -> 18 (even), 1750 * 1.4% = 24.5 -> 24 (even)
        assertThat(coffeeShop.feeFor(Money.of(1250, "EUR"))).isEqualTo(Money.of(18 + 25, "EUR"));
        assertThat(coffeeShop.feeFor(Money.of(1750, "EUR"))).isEqualTo(Money.of(24 + 25, "EUR"));
    }

    @Test
    void zeroScheduleChargesNothing() {
        var free = new FeeSchedule(0, Money.of(0, "EUR"));

        assertThat(free.feeFor(Money.of(2599, "EUR"))).isEqualTo(Money.of(0, "EUR"));
    }

    @Test
    void rejectsPercentageOutsideZeroToHundred() {
        assertThatThrownBy(() -> new FeeSchedule(-1, Money.of(0, "EUR"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FeeSchedule(10_001, Money.of(0, "EUR")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNegativeFixedPart() {
        assertThatThrownBy(() -> new FeeSchedule(140, Money.of(-1, "EUR")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAmountInAnotherCurrency() {
        assertThatThrownBy(() -> coffeeShop.feeFor(Money.of(2599, "USD"))).isInstanceOf(IllegalArgumentException.class);
    }
}
