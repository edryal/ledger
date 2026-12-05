package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.eur;

import java.time.Duration;
import java.time.Instant;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.payments.PaymentFixtures.TestMerchant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

import com.jayway.jsonpath.JsonPath;

/**
 * Fast-forwarding a payment's 7 days in the demo, and that the demo profile runs the expiry job every 2 seconds,
 * even in tests, where config/application.yaml turns it off.
 */
// This test needs the job running. The context is closed after the class, which stops the job, so it can't expire
// payments of later test classes in the shared database.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("demo")
@DirtiesContext
@Import(TestcontainersConfiguration.class)
class DemoTimeTravelTest {

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PaymentRepository payments;

    @Autowired
    PaymentIntegrity integrity;

    PaymentFixtures fixtures;
    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        fixtures = new PaymentFixtures(client, ledger, jdbc);
    }

    @Test
    void theDemoProfileTurnsTheSchedulerOn() {
        assertThat(context.getBeanNamesForType(AuthorizationExpiryScheduler.class)).hasSize(1);
        assertThat(context.getEnvironment().getProperty("ledger.payments.expiry.interval")).isEqualTo("PT2S");
        assertThat(context.getEnvironment().getProperty("ledger.payments.expiry.initial-delay")).isEqualTo("PT1S");
    }

    @Test
    void theJobExpiresAFastForwardedPaymentWithinSeconds() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.authorized(coffeeShop, catalin, 2599);
        Instant before = Instant.now();

        String json = client.post()
                .uri("/demo/api/payments/{id}/fast-forward", id)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat((String) JsonPath.read(json, "$.payment_id")).isEqualTo(id.toString());
        Instant expiresAt = Instant.parse(JsonPath.read(json, "$.expires_at"));
        assertThat(expiresAt).isBetween(before.minusSeconds(1), Instant.now());
        await().atMost(Duration.ofSeconds(10)).until(() -> fixtures.status(coffeeShop, id).equals("EXPIRED"));
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
        assertThat(integrity.check()).isEmpty();
    }

    @Test
    void onlyAuthorizedPaymentsCanBeFastForwarded() {
        TestMerchant coffeeShop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(7500);
        PaymentId id = fixtures.captured(coffeeShop, catalin, 2599);
        Instant expiresAt = payments.findById(id.value()).orElseThrow().expiresAt();

        client.post()
                .uri("/demo/api/payments/{id}/fast-forward", id)
                .exchange()
                .expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/invalid-state-transition");

        assertThat(payments.findById(id.value()).orElseThrow().expiresAt()).isEqualTo(expiresAt);
    }

    @Test
    void unknownPaymentsAre404() {
        client.post()
                .uri("/demo/api/payments/{id}/fast-forward", PaymentId.newId())
                .exchange()
                .expectStatus()
                .isNotFound();
    }
}
