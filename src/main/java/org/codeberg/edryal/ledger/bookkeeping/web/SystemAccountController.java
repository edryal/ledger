package org.codeberg.edryal.ledger.bookkeeping.web;

import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.SystemAccount;
import org.codeberg.edryal.ledger.bookkeeping.application.LedgerQueries;
import org.codeberg.edryal.ledger.bookkeeping.application.SystemAccountLine;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The platform's own accounts. Open to everyone until operator authentication exists (M5). */
@RestController
class SystemAccountController {

    private final LedgerQueries queries;

    SystemAccountController(LedgerQueries queries) {
        this.queries = queries;
    }

    record SystemAccountListResponse(List<SystemAccountResponse> data) {
    }

    record SystemAccountResponse(UUID accountId, String code, SystemAccount account, MoneyBody balance) {
    }

    @GetMapping("/v1/system-accounts")
    SystemAccountListResponse list() {
        List<SystemAccountResponse> accounts = queries.systemAccounts()
                .stream()
                .map(SystemAccountController::toResponse)
                .toList();
        return new SystemAccountListResponse(accounts);
    }

    private static SystemAccountResponse toResponse(SystemAccountLine line) {
        return new SystemAccountResponse(
                line.id().value(),
                line.code(),
                line.account(),
                MoneyBody.from(line.balance()));
    }
}
