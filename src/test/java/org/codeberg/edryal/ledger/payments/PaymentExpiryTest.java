package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.eur;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.newKey;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.payments.PaymentFixtures.TestMerchant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * Expiry of authorizations. The scheduler is off in tests, so every test calls {@link AuthorizationExpiry} itself
 * and only makes its own payments due.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentExpiryTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AuthorizationExpiry expiry;

    @Autowired
    PaymentRepository payments;

    @Autowired
    PaymentIntegrity integrity;

    PaymentFixtures fixtures;
    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
        fixtures = new PaymentFixtures(client, ledger, jdbc);
    }

    @Test
    void schedulerIsOffInTests() {
        assertThat(context.getBeanNamesForType(AuthorizationExpiryScheduler.class)).isEmpty();
    }

    @Test
    void expiresADueAuthorizationAndGivesTheMoneyBack() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        fixtures.makeDue(id);
        Money holdsBefore = ledger.balanceOf(fixtures.holds());

        int expired = expiry.expireDue(Instant.now());

        assertThat(expired).isGreaterThanOrEqualTo(1);
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("EXPIRED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
        assertThat(ledger.balanceOf(fixtures.holds())).isEqualTo(holdsBefore.minus(eur(2599)));
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(0));
        assertThat(integrity.check()).isEmpty();
    }

    @Test
    void expiryIsBookedWithItsOwnReference() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        fixtures.makeDue(id);

        expiry.expireDue(Instant.now());

        String json = client.get()
                .uri("/v1/accounts/{id}/postings?limit=1", catalin)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        assertThat((String) JsonPath.read(json, "$.data[0].reference")).isEqualTo("payment:" + id + ":expire");
        assertThat((String) JsonPath.read(json, "$.data[0].direction")).isEqualTo("CREDIT");
        assertThat((Integer) JsonPath.read(json, "$.data[0].amount.value")).isEqualTo(2599);
    }

    @Test
    void leavesAuthorizationsThatAreNotDueYet() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);

        expiry.expireDue(Instant.now());

        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("AUTHORIZED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));
    }

    @Test
    void anAuthorizationIsDueExactlyAtItsExpiryTime() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        Instant expiresAt = Instant.now().minusSeconds(3600).truncatedTo(ChronoUnit.MICROS);
        fixtures.expireAt(id, expiresAt);

        expiry.expireDue(expiresAt.minusNanos(1_000));
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("AUTHORIZED");

        expiry.expireDue(expiresAt);
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("EXPIRED");
    }

    @Test
    void leavesCapturedVoidedAndDeclinedPaymentsAlone() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(5000);
        PaymentId captured = fixtures.captured(coffeeShop, catalin, 1000);
        PaymentId voided = fixtures.authorized(coffeeShop, catalin, 1000);
        fixtures.voidPayment(coffeeShop.apiKey(), newKey(), voided).expectStatus().isOk();
        PaymentId declined = fixtures.authorized(coffeeShop, catalin, 99999);
        for (PaymentId id : List.of(captured, voided, declined)) {
            fixtures.makeDue(id);
        }
        Money catalinBefore = ledger.balanceOf(catalin);

        expiry.expireDue(Instant.now());

        assertThat(fixtures.status(coffeeShop, captured)).isEqualTo("CAPTURED");
        assertThat(fixtures.status(coffeeShop, voided)).isEqualTo("VOIDED");
        assertThat(fixtures.status(coffeeShop, declined)).isEqualTo("DECLINED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(catalinBefore);
    }

    @Test
    void findsDuePaymentsOldestFirstInBatches() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId oldest = fixtures.authorized(coffeeShop, catalin, 1000);
        PaymentId middle = fixtures.authorized(coffeeShop, catalin, 1000);
        PaymentId newest = fixtures.authorized(coffeeShop, catalin, 1000);
        // Older than anything another test makes due, so these three come first.
        fixtures.expireAt(oldest, Instant.parse("2000-01-01T00:00:01Z"));
        fixtures.expireAt(middle, Instant.parse("2000-01-01T00:00:02Z"));
        fixtures.expireAt(newest, Instant.parse("2000-01-01T00:00:03Z"));

        var firstTwo = payments.findIdsToExpire(Instant.now(), Limit.of(2));

        assertThat(firstTwo).containsExactly(oldest.value(), middle.value());
        for (PaymentId id : List.of(oldest, middle, newest)) {
            assertThat(expiry.tryExpire(id, Instant.now())).isTrue();
        }
    }

    @Test
    void skipsAPaymentCapturedAfterItWasFound() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        // Captured while still valid, then its time runs out before the job gets to it.
        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);
        fixtures.makeDue(id);

        boolean expired = expiry.tryExpire(id, Instant.now());

        assertThat(expired).isFalse();
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("CAPTURED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(2538));
    }

    @Test
    void skipsAPaymentThatIsNotDueAfterAll() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);

        boolean expired = expiry.tryExpire(id, Instant.now());

        assertThat(expired).isFalse();
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("AUTHORIZED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(4901));
    }

    @Test
    void captureAfterExpiryIs409ButVoidStillWorks() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        fixtures.makeDue(id);

        fixtures.capture(coffeeShop.apiKey(), newKey(), id)
                .expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/authorization-expired");
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("AUTHORIZED");
        assertThat(ledger.balanceOf(coffeeShop.balanceAccount())).isEqualTo(eur(0));

        fixtures.voidPayment(coffeeShop.apiKey(), newKey(), id).expectStatus().isOk();
        assertThat(fixtures.status(coffeeShop, id)).isEqualTo("VOIDED");
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
    }

    // The merchant voids while the job expires the same payment. Whoever loses is stopped by @Version or by the
    // status check, so the customer gets the money back exactly once.
    @Test
    void concurrentVoidAndExpiryGiveTheMoneyBackOnce() throws Exception {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(10000);
        List<PaymentId> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            PaymentId id = fixtures.authorized(coffeeShop, catalin, 1000);
            fixtures.makeDue(id);
            ids.add(id);
        }
        Money holdsBefore = ledger.balanceOf(fixtures.holds());

        for (PaymentId id : ids) {
            List<Callable<Boolean>> attempts = List.of(() -> {
                int status = fixtures.voidPayment(coffeeShop.apiKey(), newKey(), id)
                        .expectBody(String.class)
                        .returnResult()
                        .getStatus()
                        .value();
                return status == 200;
            }, () -> expiry.tryExpire(id, Instant.now()));
            List<Boolean> wins = runConcurrently(attempts);

            assertThat(wins).containsExactlyInAnyOrder(true, false);
            assertThat(fixtures.status(coffeeShop, id)).isIn("VOIDED", "EXPIRED");
        }

        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(10000));
        assertThat(ledger.balanceOf(fixtures.holds())).isEqualTo(holdsBefore.minus(eur(5000)));
        assertThat(integrity.check()).isEmpty();
    }

    private static List<Boolean> runConcurrently(List<Callable<Boolean>> attempts) throws Exception {
        List<Boolean> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(attempts.size())) {
            for (Future<Boolean> future : pool.invokeAll(attempts)) {
                results.add(future.get());
            }
        }
        return results;
    }
}
