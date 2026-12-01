package org.codeberg.edryal.ledger.payments;

import java.util.List;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/** Reports at {@code /actuator/health/payments} whether holds match open authorizations. */
@Component("payments")
class PaymentsHealthIndicator implements HealthIndicator {

    private final PaymentIntegrity integrity;

    PaymentsHealthIndicator(PaymentIntegrity integrity) {
        this.integrity = integrity;
    }

    @Override
    public Health health() {
        List<String> problems = integrity.check();
        return problems.isEmpty() ? Health.up().build() : Health.down().withDetail("problems", problems).build();
    }
}
