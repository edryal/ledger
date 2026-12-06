package org.codeberg.edryal.ledger.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.EUR;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.eur;
import static org.codeberg.edryal.ledger.payments.PaymentFixtures.newKey;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.payments.PaymentFixtures.TestMerchant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

/**
 * Only customer wallets can be charged. Charging platform cash would create money (a debit increases an asset), and
 * charging fees or another merchant's balance would take their money.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentAccountRulesTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PaymentIntegrity integrity;

    PaymentFixtures fixtures;

    @BeforeEach
    void setUp() {
        RestTestClient client = RestTestClient.bindToApplicationContext(context).build();
        fixtures = new PaymentFixtures(client, ledger, jdbc);
    }

    @ParameterizedTest
    @EnumSource(SystemAccount.class)
    void aSystemAccountCannotBeCharged(SystemAccount kind) {
        TestMerchant shop = fixtures.coffeeShop();
        AccountId system = ledger.systemAccount(kind, EUR);
        Map<AccountId, Money> before = systemBalances();

        expectRefused(shop, system, "PLATFORM_" + kind.name());

        assertThat(systemBalances()).isEqualTo(before);
        assertThat(paymentCount(shop)).isZero();
        assertThat(integrity.check()).isEmpty();
    }

    @Test
    void aMerchantCannotChargeItsOwnBalance() {
        TestMerchant shop = fixtures.coffeeShop();
        fixtures.deposit(shop.balanceAccount(), 5000);

        expectRefused(shop, shop.balanceAccount(), "MERCHANT_BALANCE");

        assertThat(ledger.balanceOf(shop.balanceAccount())).isEqualTo(eur(5000));
        assertThat(paymentCount(shop)).isZero();
    }

    @Test
    void aMerchantCannotChargeAnotherMerchantsBalance() {
        TestMerchant shop = fixtures.coffeeShop();
        TestMerchant bakery = fixtures.coffeeShop();
        fixtures.deposit(bakery.balanceAccount(), 5000);

        expectRefused(shop, bakery.balanceAccount(), "MERCHANT_BALANCE");

        assertThat(ledger.balanceOf(bakery.balanceAccount())).isEqualTo(eur(5000));
        assertThat(paymentCount(shop)).isZero();
    }

    @Test
    void aCustomerWalletCanStillBeCharged() {
        TestMerchant shop = fixtures.coffeeShop();
        AccountId catalin = fixtures.walletWith(5000);

        fixtures.authorize(shop.apiKey(), newKey(), catalin, 2599)
                .expectStatus()
                .isCreated()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("AUTHORIZED");

        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(2401));
        assertThat(paymentCount(shop)).isEqualTo(1);
    }

    private void expectRefused(TestMerchant shop, AccountId account, String actualType) {
        String string = "account %s is a %s account, allowed here: [CUSTOMER_WALLET]";
        fixtures.authorize(shop.apiKey(), newKey(), account, 2599)
                .expectStatus()
                .isEqualTo(422)
                .expectBody()
                .jsonPath("$.type")
                .isEqualTo("/problems/account-not-allowed")
                .jsonPath("$.detail")
                .isEqualTo(string.formatted(account, actualType));
    }

    private long paymentCount(TestMerchant shop) {
        String sql = "SELECT count(*) FROM payments WHERE merchant_id = :merchantId";
        return jdbc.sql(sql).param("merchantId", shop.id().value()).query(Long.class).single();
    }

    private Map<AccountId, Money> systemBalances() {
        return List.of(SystemAccount.values())
                .stream()
                .map(kind -> ledger.systemAccount(kind, EUR))
                .collect(Collectors.toMap(Function.identity(), ledger::balanceOf));
    }
}
