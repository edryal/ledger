package org.codeberg.edryal.ledger.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The scheduler is only a trigger: on by default, off with a property, and it goes on while batches come back full. */
class WebhookDispatchSchedulerTest {

    private final WebhookDispatcher dispatcher = mock(WebhookDispatcher.class);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(WebhookDispatcher.class, () -> dispatcher)
            .withUserConfiguration(WebhookDispatchScheduler.class);

    @Test
    void isOnByDefault() {
        runner.run(context -> assertThat(context).hasSingleBean(WebhookDispatchScheduler.class));
    }

    @Test
    void isOffWhenDisabled() {
        runner.withPropertyValues("ledger.webhooks.dispatch.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(WebhookDispatchScheduler.class));
    }

    @Test
    void goesOnWhileBatchesAreFull() {
        when(dispatcher.dispatchDue(any())).thenReturn(50, 50, 3);

        new WebhookDispatchScheduler(dispatcher).run();

        verify(dispatcher, times(3)).dispatchDue(any());
    }

    @Test
    void stopsAfterOneCallWhenLittleIsDue() {
        Instant before = Instant.now();
        when(dispatcher.dispatchDue(any())).thenReturn(0);

        new WebhookDispatchScheduler(dispatcher).run();

        ArgumentCaptor<Instant> now = ArgumentCaptor.forClass(Instant.class);
        verify(dispatcher, times(1)).dispatchDue(now.capture());
        assertThat(now.getValue()).isBetween(before, Instant.now());
    }
}
