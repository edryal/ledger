package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentRepositoryTest {

    @Autowired
    PaymentRepository payments;

    @Autowired
    TransactionTemplate transaction;

    private final List<UUID> created = new ArrayList<>();

    // These payments are saved without posting their holds, which the payments health check would report.
    // Other test classes share this database, so remove them again.
    @AfterEach
    void deleteCreatedPayments() {
        payments.deleteAllById(created);
    }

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
    void savesRefundsWithThePayment() {
        Payment payment = newPayment();
        payment.capture(Instant.now());
        payment.refund(Money.of(1000, "EUR"), Instant.now());
        payment.refund(Money.of(500, "EUR"), Instant.now());
        payments.save(payment);

        // findById runs in its own transaction, so the lazy refunds must be read inside one too.
        List<Long> refundAmounts = transaction.execute(status -> {
            Payment loaded = payments.findById(payment.id().value()).orElseThrow();
            return loaded.refunds().stream().map(refund -> refund.amount().minorUnits()).toList();
        });

        assertThat(refundAmounts).containsExactly(1000L, 500L);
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

    private Payment newPayment() {
        Payment payment = Payment.authorized(
                PaymentId.newId(),
                MerchantId.newId(),
                AccountId.newId(),
                Money.of(2599, "EUR"),
                Money.of(61, "EUR"),
                "Flat white and croissant",
                Instant.now());
        created.add(payment.id().value());
        return payment;
    }
}
