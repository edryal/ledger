package org.codeberg.edryal.ledger.bookkeeping.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Currency;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.codeberg.edryal.ledger.bookkeeping.PostEntry;
import org.codeberg.edryal.ledger.bookkeeping.Posting;
import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.common.Money;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SystemAccountControllerTest {

    private static final Currency EUR = Currency.getInstance("EUR");

    @Autowired
    WebApplicationContext context;

    @Autowired
    Ledger ledger;

    RestTestClient client;

    @BeforeEach
    void setUp() {
        client = RestTestClient.bindToApplicationContext(context).build();
    }

    @Test
    void listsCashHoldsAndFeesForEachSupportedCurrencySortedByCode() {
        String json = systemAccounts();

        List<String> codes = JsonPath.read(json, "$.data[*].code");
        assertThat(codes).containsExactly(
                "platform.cash.EUR",
                "platform.cash.RON",
                "platform.cash.USD",
                "platform.fees.EUR",
                "platform.fees.RON",
                "platform.fees.USD",
                "platform.holds.EUR",
                "platform.holds.RON",
                "platform.holds.USD");
    }

    @Test
    void eachAccountHasTheIdTheLedgerUses() {
        String json = systemAccounts();

        for (Currency currency : ledger.supportedCurrencies()) {
            for (SystemAccount account : SystemAccount.values()) {
                String code = account.code(currency);
                AccountId expected = ledger.systemAccount(account, currency);
                List<String> ids = JsonPath.read(json, "$.data[?(@.code == '" + code + "')].account_id");
                List<String> names = JsonPath.read(json, "$.data[?(@.code == '" + code + "')].account");
                List<String> currencies = JsonPath.read(json, "$.data[?(@.code == '" + code + "')].balance.currency");
                assertThat(ids).containsExactly(expected.toString());
                assertThat(names).containsExactly(account.name());
                assertThat(currencies).containsExactly(currency.getCurrencyCode());
            }
        }
    }

    @Test
    void balancesAreCurrent() {
        AccountId cash = ledger.systemAccount(SystemAccount.CASH, EUR);
        AccountId wallet = ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
        Money before = ledger.balanceOf(cash);
        var deposit = new PostEntry(
                "deposit:" + UUID.randomUUID(),
                "deposit",
                List.of(Posting.debit(cash, Money.of(2599, EUR)), Posting.credit(wallet, Money.of(2599, EUR))));
        ledger.post(deposit);

        String json = systemAccounts();

        List<Number> cashBalance = JsonPath.read(json, "$.data[?(@.code == 'platform.cash.EUR')].balance.value");
        assertThat(cashBalance).hasSize(1);
        assertThat(cashBalance.getFirst().longValue()).isEqualTo(before.minorUnits() + 2599);
    }

    private String systemAccounts() {
        return client.get()
                .uri("/v1/system-accounts")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
    }
}
