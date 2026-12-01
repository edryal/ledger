package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentRepositoryTest {

    @Autowired
    PaymentRepository payments;

    @Test
    void savesAndLoadsAPayment() {
        Payment saved = payments.save(newPayment());

        Payment loaded = payments.findById(saved.id().value()).orElseThrow();

        assertThat(loaded.status()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(loaded.amount()).isEqualTo(Money.of(2599, "EUR"));
        assertThat(loaded.fee()).isEqualTo(Money.of(61, "EUR"));
        assertThat(loaded.createdAt()).isEqualTo(saved.createdAt());
        assertThat(loaded.version()).isZero();
    }

    @Test
    void eachSaveIncreasesTheVersion() {
        Payment payment = payments.save(newPayment());

        payment.capture(Instant.now());
        Payment captured = payments.save(payment);

        assertThat(captured.version()).isEqualTo(1);
        assertThat(payments.findById(payment.id().value()).orElseThrow().status()).isEqualTo(PaymentStatus.CAPTURED);
    }

    @Test
    void concurrentChangesToTheSamePaymentFail() {
        var id = payments.save(newPayment()).id().value();

        // Two requests load the same payment, version 0.
        Payment forCapture = payments.findById(id).orElseThrow();
        Payment forVoid = payments.findById(id).orElseThrow();

        // The first one wins and bumps the version to 1.
        forCapture.capture(Instant.now());
        payments.save(forCapture);

        // The second one still has version 0, so its update matches no row.
        forVoid.voidAuthorization(Instant.now());
        assertThatThrownBy(() -> payments.save(forVoid)).isInstanceOf(ObjectOptimisticLockingFailureException.class);

        assertThat(payments.findById(id).orElseThrow().status()).isEqualTo(PaymentStatus.CAPTURED);
    }

    private static Payment newPayment() {
        return Payment.authorized(
                PaymentId.newId(),
                MerchantId.newId(),
                AccountId.newId(),
                Money.of(2599, "EUR"),
                Money.of(61, "EUR"),
                "Flat white and croissant",
                Instant.now());
    }
}
