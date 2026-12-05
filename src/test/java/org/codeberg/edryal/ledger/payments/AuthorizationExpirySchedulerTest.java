package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The scheduler is only a trigger: on by default, off with a property, and it runs expiry with the current time. */
class AuthorizationExpirySchedulerTest {

    private final AuthorizationExpiry expiry = mock(AuthorizationExpiry.class);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(AuthorizationExpiry.class, () -> expiry)
            .withUserConfiguration(AuthorizationExpiryScheduler.class);

    @Test
    void isOnByDefault() {
        runner.run(context -> assertThat(context).hasSingleBean(AuthorizationExpiryScheduler.class));
    }

    @Test
    void isOnWhenEnabled() {
        runner.withPropertyValues("ledger.payments.expiry.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(AuthorizationExpiryScheduler.class));
    }

    @Test
    void isOffWhenDisabled() {
        runner.withPropertyValues("ledger.payments.expiry.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(AuthorizationExpiryScheduler.class));
    }

    @Test
    void runExpiresWithTheCurrentTime() {
        Instant before = Instant.now();

        new AuthorizationExpiryScheduler(expiry).run();

        ArgumentCaptor<Instant> now = ArgumentCaptor.forClass(Instant.class);
        verify(expiry).expireDue(now.capture());
        assertThat(now.getValue()).isBetween(before, Instant.now());
    }
}
