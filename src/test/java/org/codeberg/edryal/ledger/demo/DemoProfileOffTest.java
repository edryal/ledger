package org.codeberg.edryal.ledger.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

/** Without the demo profile, nothing of the demo exists: no page, no endpoint that can break or rush data. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class DemoProfileOffTest {

    @Autowired
    WebApplicationContext context;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
    }

    @Test
    void noDemoBeansExist() {
        assertThat(context.getBeanNamesForType(PaymentBurst.class)).isEmpty();
        assertThat(context.getBeanNamesForType(BurstController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(DemoWebConfiguration.class)).isEmpty();
        assertThat(context.containsBean("ledgerTampering")).isFalse();
        assertThat(context.containsBean("demoLedgerController")).isFalse();
        assertThat(context.containsBean("demoTimeTravelController")).isFalse();
    }

    @Test
    void thePageIsNotServed() {
        client.get().uri("/demo").exchange().expectStatus().isNotFound();
        client.get().uri("/demo/index.html").exchange().expectStatus().isNotFound();
        client.get().uri("/demo/demo.js").exchange().expectStatus().isNotFound();
    }

    @Test
    void theDemoEndpointsDoNotExist() {
        String id = UUID.randomUUID().toString();
        post("/demo/api/ledger/accounts/" + id + "/tamper", "{\"amount\": 100}");
        post("/demo/api/ledger/accounts/" + id + "/repair", "{}");
        post("/demo/api/ledger/journal-entries/" + id + "/rewrite", "{}");
        post("/demo/api/payments/" + id + "/fast-forward", "{}");
        post("/demo/api/payment-bursts", "{}");
    }

    private void post(String uri, String body) {
        client.post()
                .uri(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange()
                .expectStatus()
                .isNotFound();
    }
}
