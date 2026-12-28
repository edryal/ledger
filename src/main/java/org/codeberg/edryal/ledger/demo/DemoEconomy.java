package org.codeberg.edryal.ledger.demo;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.common.web.AmountBody;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;

/**
 * The shop and the customers of the live demo. They're created through the public API when someone first opens the
 * page, and kept in memory, so a reload or a second tab shows the same economy. After a restart there is a new one.
 */
@Component
@Profile("demo")
class DemoEconomy {

    private static final String CURRENCY = "EUR";
    private static final List<NewCustomer> CUSTOMERS = List.of(
            new NewCustomer("Ana", 12_000),
            new NewCustomer("Bogdan", 4_500),
            new NewCustomer("Carol", 20_000),
            new NewCustomer("Dan", 1_500),
            new NewCustomer("Elena", 8_000));

    private final LocalApi api;
    private final DemoShop demoShop;
    private Economy current;

    DemoEconomy(LocalApi api, DemoShop demoShop) {
        this.api = api;
        this.demoShop = demoShop;
    }

    /** @param since when it was created, all its journal entries are from then or later */
    record Economy(Instant since, Shop shop, List<Customer> customers) {
    }

    record Shop(UUID merchantId, String name, String apiKey, UUID balanceAccountId) {
    }

    record Customer(UUID accountId, String name) {
    }

    private record NewCustomer(String name, long depositCents) {
    }

    private record CreateMerchant(String name, String currency, int feeBasisPoints, long feeFixed) {
    }

    private record SetWebhookEndpoint(String url) {
    }

    private record OpenAccount(String type, String currency, UUID ownerId) {
    }

    private record Deposit(UUID accountId, AmountBody amount, String description) {
    }

    /** The current economy, created now if there is none. Synchronized, so two tabs opened at once get the same one. */
    synchronized Economy current() {
        if (current == null) {
            current = create();
        }
        return current;
    }

    /** Starts over with new accounts. The old ones stay in the ledger, nothing is ever deleted from it. */
    synchronized Economy startOver() {
        current = create();
        return current;
    }

    private Economy create() {
        // The ledger stores microseconds. Truncated the same way, this can't be later than the first entry.
        Instant since = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Shop shop = createShop();
        List<Customer> customers = new ArrayList<>();
        for (NewCustomer customer : CUSTOMERS) {
            customers.add(createCustomer(customer));
        }
        return new Economy(since, shop, List.copyOf(customers));
    }

    private Shop createShop() {
        String name = "Coffee Shop";
        JsonNode merchant = api.create("/v1/merchants", new CreateMerchant(name, CURRENCY, 140, 25));
        UUID merchantId = uuid(merchant, "id");
        String apiKey = merchant.get("api_key").asString();

        String webhookUrl = api.baseUrl() + "/demo/api/shops/" + merchantId + "/webhooks";
        JsonNode endpoint = api.put("/v1/webhook-endpoint", apiKey, new SetWebhookEndpoint(webhookUrl));
        demoShop.open(merchantId, endpoint.get("secret").asString());
        return new Shop(merchantId, name, apiKey, uuid(merchant, "balance_account_id"));
    }

    private Customer createCustomer(NewCustomer customer) {
        var account = new OpenAccount("CUSTOMER_WALLET", CURRENCY, UUID.randomUUID());
        UUID accountId = uuid(api.create("/v1/accounts", account), "id");
        var amount = new AmountBody(customer.depositCents(), Currency.getInstance(CURRENCY));
        api.create("/v1/deposits", new Deposit(accountId, amount, "First deposit"));
        return new Customer(accountId, customer.name());
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(node.get(field).asString());
    }
}
