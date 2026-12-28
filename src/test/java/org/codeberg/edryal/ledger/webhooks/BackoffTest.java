package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class BackoffTest {

    @ParameterizedTest
    @CsvSource(textBlock = """
            1, PT30S
            2, PT1M
            3, PT2M
            4, PT4M
            5, PT8M
            9, PT2H8M
            """)
    void doublesAfterEachFailureWithoutJitter(int attempts, Duration expected) {
        assertThat(Backoff.delayAfter(attempts, 0.5)).isEqualTo(expected);
    }

    @Test
    void jitterMovesTheDelayByUpTo20Percent() {
        assertThat(Backoff.delayAfter(1, 0.0)).isEqualTo(Duration.ofSeconds(24));
        assertThat(Backoff.delayAfter(1, 0.25)).isEqualTo(Duration.ofSeconds(27));
        assertThat(Backoff.delayAfter(1, 0.75)).isEqualTo(Duration.ofSeconds(33));
        // random is below 1, so the delay stays below 36 seconds
        assertThat(Backoff.delayAfter(1, Math.nextDown(1.0))).isEqualTo(Duration.ofSeconds(36));
        assertThat(Backoff.delayAfter(4, 0.0)).isEqualTo(Duration.ofMillis(192_000));
    }

    @Test
    void allRetriesTogetherTakeAboutFourHours() {
        Duration total = Duration.ZERO;
        for (int attempts = 1; attempts < Backoff.MAX_ATTEMPTS; attempts++) {
            total = total.plus(Backoff.delayAfter(attempts, 0.5));
        }

        assertThat(total).isEqualTo(Duration.ofSeconds(30 * 511));
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, -1 })
    void attemptsBelowOneAreAMistake(int attempts) {
        assertThatThrownBy(() -> Backoff.delayAfter(attempts, 0.5)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("attempts must be 1 or more: " + attempts);
    }
}
