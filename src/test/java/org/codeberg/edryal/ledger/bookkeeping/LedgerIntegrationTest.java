package org.codeberg.edryal.ledger.bookkeeping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import org.codeberg.edryal.ledger.TestcontainersConfiguration;
import org.codeberg.edryal.ledger.common.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.test.ApplicationModuleTest;

@ApplicationModuleTest
@Import(TestcontainersConfiguration.class)
class LedgerIntegrationTest {

    private static final Currency EUR = Currency.getInstance("EUR");
    private static final Currency USD = Currency.getInstance("USD");

    @Autowired
    Ledger ledger;

    @Autowired
    JdbcClient jdbc;

    @Test
    void newAccountStartsAtZero() {
        AccountId id = openWallet();

        assertThat(ledger.balanceOf(id)).isEqualTo(Money.zero(EUR));
    }

    @Test
    void unknownAccountIsNotFound() {
        assertThatThrownBy(() -> ledger.balanceOf(AccountId.newId())).isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void balanceHasTheAccountsCurrency() {
        AccountId id = ledger.open(new OpenAccount(AccountType.MERCHANT_BALANCE, USD, UUID.randomUUID()));

        assertThat(ledger.balanceOf(id)).isEqualTo(Money.zero(USD));
    }

    @Test
    void eachAccountGetsItsOwnId() {
        var command = new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID());

        assertThat(ledger.open(command)).isNotEqualTo(ledger.open(command));
    }

    @Test
    void requireTypeAcceptsAnAllowedType() {
        AccountId wallet = openWallet();
        AccountId merchant = ledger.open(new OpenAccount(AccountType.MERCHANT_BALANCE, EUR, UUID.randomUUID()));

        ledger.requireType(wallet, AccountType.CUSTOMER_WALLET);
        ledger.requireType(wallet, AccountType.CUSTOMER_WALLET, AccountType.MERCHANT_BALANCE);
        ledger.requireType(merchant, AccountType.MERCHANT_BALANCE);
        ledger.requireType(merchant, AccountType.CUSTOMER_WALLET, AccountType.MERCHANT_BALANCE);
    }

    @Test
    void requireTypeRefusesAnotherType() {
        AccountId merchant = ledger.open(new OpenAccount(AccountType.MERCHANT_BALANCE, EUR, UUID.randomUUID()));

        assertThatThrownBy(() -> ledger.requireType(merchant, AccountType.CUSTOMER_WALLET))
                .isInstanceOf(AccountNotAllowedException.class)
                .hasMessage("account %s is a MERCHANT_BALANCE account, allowed here: [CUSTOMER_WALLET]", merchant);
    }

    @Test
    void requireTypeRefusesEverySystemAccount() {
        for (Currency currency : ledger.supportedCurrencies()) {
            for (SystemAccount kind : SystemAccount.values()) {
                AccountId system = ledger.systemAccount(kind, currency);

                String string = "account %s is a PLATFORM_%s account, allowed here: [CUSTOMER_WALLET, MERCHANT_BALANCE]";
                assertThatThrownBy(
                        () -> ledger.requireType(system, AccountType.CUSTOMER_WALLET, AccountType.MERCHANT_BALANCE))
                                .isInstanceOf(AccountNotAllowedException.class)
                                .hasMessage(string, system, kind.name());
            }
        }
    }

    @Test
    void requireTypeOfAnUnknownAccountIsNotFound() {
        assertThatThrownBy(() -> ledger.requireType(AccountId.newId(), AccountType.CUSTOMER_WALLET))
                .isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void depositIncreasesWalletAndCash() {
        AccountId wallet = openWallet();
        Money cashBefore = ledger.balanceOf(cash());

        PostResult result = deposit(wallet, 10000);

        assertThat(result).isInstanceOf(PostResult.Posted.class);
        assertThat(ledger.balanceOf(wallet)).isEqualTo(eur(10000));
        assertThat(ledger.balanceOf(cash())).isEqualTo(cashBefore.plus(eur(10000)));
    }

    @Test
    void transferMovesMoneyBetweenWallets() {
        AccountId catalin = openWallet();
        AccountId bob = openWallet();
        deposit(catalin, 10000);

        PostResult result = transfer(catalin, bob, 2500);

        assertThat(result).isInstanceOf(PostResult.Posted.class);
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(7500));
        assertThat(ledger.balanceOf(bob)).isEqualTo(eur(2500));
    }

    @Test
    void insufficientFundsIsRejectedAndNothingChanges() {
        AccountId catalin = openWallet();
        AccountId bob = openWallet();
        deposit(catalin, 1500);

        PostResult result = transfer(catalin, bob, 6000);

        assertThat(result).isEqualTo(new PostResult.Rejected(RejectionReason.INSUFFICIENT_FUNDS, catalin));
        assertThat(ledger.balanceOf(catalin)).isEqualTo(eur(1500));
        assertThat(ledger.balanceOf(bob)).isEqualTo(eur(0));
    }

    @Test
    void sameReferenceCannotBePostedTwice() {
        AccountId wallet = openWallet();
        String reference = "deposit:" + UUID.randomUUID();
        var command = new PostEntry(
                reference,
                "deposit",
                List.of(Posting.debit(cash(), eur(100)), Posting.credit(wallet, eur(100))));

        ledger.post(command);

        Money cashBefore = ledger.balanceOf(cash());

        assertThatThrownBy(() -> ledger.post(command)).isInstanceOf(DuplicateReferenceException.class);
        // The entry, its postings and the balances are one statement, so the failed one wrote nothing.
        assertThat(ledger.balanceOf(wallet)).isEqualTo(eur(100));
        assertThat(ledger.balanceOf(cash())).isEqualTo(cashBefore);
        assertThat(postingsOf(wallet)).hasSize(1);
    }

    @Test
    void postingsAreStoredExactlyAsPosted() {
        AccountId wallet = openWallet();
        AccountId merchant = ledger.open(new OpenAccount(AccountType.MERCHANT_BALANCE, EUR, UUID.randomUUID()));
        var command = new PostEntry(
                "split:" + UUID.randomUUID(),
                "split",
                List.of(
                        Posting.debit(cash(), eur(1000)),
                        Posting.credit(wallet, eur(600)),
                        Posting.credit(merchant, eur(400))));

        var posted = (PostResult.Posted) ledger.post(command);

        String sql = """
                SELECT p.account_id, p.direction, p.amount, p.currency, p.posted_at = e.posted_at AS same_time
                FROM postings p
                JOIN journal_entries e ON e.id = p.entry_id
                WHERE p.entry_id = :entryId
                ORDER BY p.amount DESC
                """;
        List<String> rows = jdbc.sql(sql).param("entryId", posted.entryId().value()).query((resultSet, rowNum) -> {
            return "%s %s %d %s %b".formatted(
                    resultSet.getObject("account_id"),
                    resultSet.getString("direction"),
                    resultSet.getLong("amount"),
                    resultSet.getString("currency"),
                    resultSet.getBoolean("same_time"));
        }).list();
        assertThat(rows).containsExactly(
                cash() + " DEBIT 1000 EUR true",
                wallet + " CREDIT 600 EUR true",
                merchant + " CREDIT 400 EUR true");
    }

    @Test
    void severalPostingsOnOneAccountAllCount() {
        AccountId wallet = openWallet();
        Money cashBefore = ledger.balanceOf(cash());
        List<Posting> postings = List.of(
                Posting.debit(cash(), eur(1000)),
                Posting.credit(wallet, eur(600)),
                Posting.credit(wallet, eur(400)));
        var command = new PostEntry("twice:" + UUID.randomUUID(), "two credits to one wallet", postings);

        ledger.post(command);

        assertThat(ledger.balanceOf(wallet)).isEqualTo(eur(1000));
        assertThat(ledger.balanceOf(cash())).isEqualTo(cashBefore.plus(eur(1000)));
        assertThat(postingsOf(wallet)).containsExactlyInAnyOrder(600L, 400L);
    }

    private List<Long> postingsOf(AccountId account) {
        String sql = "SELECT amount FROM postings WHERE account_id = :accountId";
        return jdbc.sql(sql).param("accountId", account.value()).query(Long.class).list();
    }

    @Test
    void unbalancedEntryIsRejected() {
        AccountId wallet = openWallet();

        assertThatThrownBy(() -> {
            PostEntry command = new PostEntry(
                    "test:" + UUID.randomUUID(),
                    "unbalanced",
                    List.of(Posting.debit(cash(), eur(100)), Posting.credit(wallet, eur(99))));
            ledger.post(command);
        }).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void postingToUnknownAccountFails() {
        assertThatThrownBy(() -> {
            PostEntry command = new PostEntry(
                    "test:" + UUID.randomUUID(),
                    "unknown",
                    List.of(Posting.debit(cash(), eur(100)), Posting.credit(AccountId.newId(), eur(100))));
            ledger.post(command);
        }).isInstanceOf(AccountNotFoundException.class);
    }

    @Test
    void postingInWrongCurrencyFails() {
        AccountId wallet = openWallet();

        assertThatThrownBy(() -> {
            List<Posting> postings = List.of(
                    Posting.debit(ledger.systemAccount(SystemAccount.CASH, USD), Money.of(100, USD)),
                    Posting.credit(wallet, Money.of(100, USD)));
            PostEntry command = new PostEntry("test:" + UUID.randomUUID(), "wrong currency", postings);
            ledger.post(command);
        }).isInstanceOf(CurrencyMismatchException.class);
    }

    @Test
    void concurrentTransfersNeverOverspendOrLoseMoney() throws Exception {
        int walletCount = 5;
        long startingBalance = 1000;
        List<AccountId> wallets = new ArrayList<>();

        for (int i = 0; i < walletCount; i++) {
            AccountId wallet = openWallet();
            deposit(wallet, startingBalance);
            wallets.add(wallet);
        }

        List<Callable<PostResult>> transfers = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            transfers.add(() -> {
                var random = ThreadLocalRandom.current();
                int from = random.nextInt(walletCount);
                int to = (from + 1 + random.nextInt(walletCount - 1)) % walletCount;
                return transfer(wallets.get(from), wallets.get(to), 1 + random.nextInt(400));
            });
        }

        List<PostResult> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (Future<PostResult> future : pool.invokeAll(transfers)) {
                // rethrows any exception, e.g. a deadlock
                results.add(future.get());
            }
        }

        long total = 0;
        for (AccountId wallet : wallets) {
            Money balance = ledger.balanceOf(wallet);
            assertThat(balance.isNegative()).isFalse();
            total += balance.minorUnits();
        }

        assertThat(total).isEqualTo(walletCount * startingBalance);
        assertThat(results).hasOnlyElementsOfTypes(PostResult.Posted.class, PostResult.Rejected.class);
        assertThat(results).hasAtLeastOneElementOfType(PostResult.Posted.class);
    }

    @Test
    void openingAccountInUnsupportedCurrencyFails() {
        Currency chf = Currency.getInstance("CHF");

        assertThatThrownBy(() -> ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, chf, UUID.randomUUID())))
                .isInstanceOf(UnsupportedCurrencyException.class);
    }

    @Test
    void systemAccountInUnsupportedCurrencyFails() {
        assertThatThrownBy(() -> ledger.systemAccount(SystemAccount.CASH, Currency.getInstance("CHF")))
                .isInstanceOf(UnsupportedCurrencyException.class);
    }

    private AccountId openWallet() {
        return ledger.open(new OpenAccount(AccountType.CUSTOMER_WALLET, EUR, UUID.randomUUID()));
    }

    private AccountId cash() {
        return ledger.systemAccount(SystemAccount.CASH, EUR);
    }

    private PostResult deposit(AccountId wallet, long cents) {
        PostEntry command = new PostEntry(
                "deposit:" + UUID.randomUUID(),
                "deposit",
                List.of(Posting.debit(cash(), eur(cents)), Posting.credit(wallet, eur(cents))));
        return ledger.post(command);
    }

    private PostResult transfer(AccountId from, AccountId to, long cents) {
        PostEntry command = new PostEntry(
                "transfer:" + UUID.randomUUID(),
                "transfer",
                List.of(Posting.debit(from, eur(cents)), Posting.credit(to, eur(cents))));
        return ledger.post(command);
    }

    private static Money eur(long cents) {
        return Money.of(cents, EUR);
    }
}
