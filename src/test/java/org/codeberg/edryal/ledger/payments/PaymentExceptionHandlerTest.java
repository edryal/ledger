package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

class PaymentExceptionHandlerTest {

    // Over HTTP, which of two concurrent requests loses and how is up to timing, so the mapping is tested directly.
    @Test
    void concurrentModificationIs409WithoutHibernateDetails() {
        var exception = new ObjectOptimisticLockingFailureException(Payment.class, UUID.randomUUID());

        ProblemDetail problem = new PaymentExceptionHandler().concurrentModification(exception);

        assertThat(problem.getStatus()).isEqualTo(409);
        assertThat(problem.getType()).isEqualTo(URI.create("/problems/concurrent-modification"));
        assertThat(problem.getDetail()).doesNotContain("Payment").doesNotContain("org.");
    }
}
