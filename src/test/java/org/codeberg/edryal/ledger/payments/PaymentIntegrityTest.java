package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.merchants.MerchantId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentIntegrityTest {

    private static final Currency EUR = Currency.getInstance("EUR");

    @Autowired
    PaymentIntegrity integrity;

    @Autowired
    PaymentsHealthIndicator health;

    @Autowired
    PaymentRepository payments;

    @Autowired
    Ledger ledger;

    @Test
    void holdsMatchOpenAuthorizations() {
        // Every other test authorizes through PaymentService, which posts the holds.
        assertThat(integrity.check()).isEmpty();
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    void detectsAnAuthorizationWithoutHolds() {
        AccountId wallet = ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));

        // Simulate a bug: a payment saved as AUTHORIZED without moving any money into holds.
        Payment broken = Payment.authorized(
                PaymentId.newId(),
                MerchantId.newId(),
                wallet,
                Money.of(2599, EUR),
                Money.of(61, EUR),
                "broken",
                Instant.now());
        payments.save(broken);

        try {
            assertThat(integrity.check()).singleElement().asString().contains("holds EUR");
            assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
        } finally {
            // Other tests share this database, so remove the broken payment again.
            payments.deleteById(broken.id().value());
        }

        assertThat(integrity.check()).isEmpty();
    }
}
