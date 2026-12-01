package org.codeberg.edryal.ledger.merchants;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Currency;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.common.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class MerchantDirectoryTest {

    private static final Currency EUR = Currency.getInstance("EUR");

    @Autowired
    MerchantService service;

    @Autowired
    MerchantDirectory directory;

    @Autowired
    JdbcClient jdbc;

    @Test
    void findsMerchantByItsApiKey() {
        CreatedMerchant created = createCoffeeShop();

        assertThat(directory.findByApiKey(created.apiKey())).contains(created.merchant());
    }

    @Test
    void unknownApiKeyFindsNothing() {
        createCoffeeShop();

        assertThat(directory.findByApiKey("sk_test_not-a-real-key")).isEmpty();
    }

    @Test
    void storesOnlyTheHashAndAShortPrefix() {
        CreatedMerchant created = createCoffeeShop();
        String sql = "SELECT key_hash FROM api_keys WHERE merchant_id = :merchantId";
        byte[] storedHash = jdbc.sql(sql)
                .param("merchantId", created.merchant().id().value())
                .query(byte[].class)
                .single();

        assertThat(storedHash).isEqualTo(ApiKeys.hash(created.apiKey()));
        assertThat(ApiKeys.visiblePrefix(created.apiKey())).hasSize(12).isNotEqualTo(created.apiKey());
    }

    @Test
    void getReturnsTheStoredMerchant() {
        CreatedMerchant created = createCoffeeShop();

        assertThat(directory.get(created.merchant().id())).isEqualTo(created.merchant());
    }

    @Test
    void getUnknownMerchantThrows() {
        assertThatThrownBy(() -> directory.get(MerchantId.newId())).isInstanceOf(MerchantNotFoundException.class);
    }

    @Test
    void fixedFeeMustBeInTheMerchantsCurrency() {
        var dollarFee = new FeeSchedule(140, Money.of(25, "USD"));

        assertThatThrownBy(() -> service.create("Mixed", EUR, dollarFee)).isInstanceOf(IllegalArgumentException.class);
    }

    private CreatedMerchant createCoffeeShop() {
        return service.create("Coffee Shop", EUR, new FeeSchedule(140, Money.of(25, EUR)));
    }
}
