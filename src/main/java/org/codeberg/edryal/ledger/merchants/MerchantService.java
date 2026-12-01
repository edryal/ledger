package org.codeberg.edryal.ledger.merchants;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.Optional;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.AccountType;
import org.codeberg.edryal.ledger.bookkeeping.Ledger;
import org.codeberg.edryal.ledger.bookkeeping.OpenAccount;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class MerchantService implements MerchantDirectory {

    private final Ledger ledger;
    private final MerchantRepository merchants;

    MerchantService(Ledger ledger, MerchantRepository merchants) {
        this.ledger = ledger;
        this.merchants = merchants;
    }

    /** Creates a merchant with its balance account and a first API key, all in one transaction. */
    CreatedMerchant create(String name, Currency currency, FeeSchedule feeSchedule) {
        if (!feeSchedule.fixed().currency().equals(currency)) {
            throw new IllegalArgumentException("fixed fee must be in the merchant's currency " + currency);
        }

        MerchantId id = MerchantId.newId();
        AccountId balanceAccount = ledger.open(new OpenAccount(AccountType.MERCHANT_BALANCE, currency, id.value()));
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        var merchant = new Merchant(id, name, currency, balanceAccount, feeSchedule, now);
        merchants.insert(merchant);

        String apiKey = ApiKeys.generate();
        merchants.insertApiKey(id, ApiKeys.hash(apiKey), ApiKeys.visiblePrefix(apiKey), now);
        return new CreatedMerchant(merchant, apiKey);
    }

    @Override
    @Transactional(readOnly = true)
    public Merchant get(MerchantId id) {
        return merchants.findById(id).orElseThrow(() -> new MerchantNotFoundException(id));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Merchant> findByApiKey(String apiKey) {
        return merchants.findByApiKeyHash(ApiKeys.hash(apiKey));
    }
}
