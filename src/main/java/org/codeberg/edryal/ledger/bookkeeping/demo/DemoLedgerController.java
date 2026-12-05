package org.codeberg.edryal.ledger.bookkeeping.demo;

import java.net.URI;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.bookkeeping.JournalEntryId;
import org.codeberg.edryal.ledger.common.Money;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.codeberg.edryal.ledger.common.web.Problems;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

/** Demo only, see {@link LedgerTampering}. Exists only with the {@code demo} profile. */
@RestController
@Profile("demo")
@RequestMapping("/demo/api/ledger")
class DemoLedgerController {

    private final LedgerTampering tampering;

    DemoLedgerController(LedgerTampering tampering) {
        this.tampering = tampering;
    }

    record TamperRequest(@Positive long amount) {
    }

    record BalanceResponse(UUID accountId, MoneyBody storedBalance) {
    }

    @PostMapping("/accounts/{id}/tamper")
    BalanceResponse tamper(@PathVariable UUID id, @Valid @RequestBody TamperRequest request) {
        Money stored = tampering.tamper(new AccountId(id), request.amount());
        return new BalanceResponse(id, MoneyBody.from(stored));
    }

    @PostMapping("/accounts/{id}/repair")
    BalanceResponse repair(@PathVariable UUID id) {
        Money stored = tampering.repair(new AccountId(id));
        return new BalanceResponse(id, MoneyBody.from(stored));
    }

    /** Always answers 409 with the database's refusal, unless the entry is unknown (404). */
    @PostMapping("/journal-entries/{id}/rewrite")
    ProblemDetail rewriteHistory(@PathVariable UUID id) {
        String refusal = tampering.rewriteHistory(new JournalEntryId(id));
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, refusal);
        problem.setType(URI.create("/problems/append-only"));
        problem.setTitle("Journal is append-only");
        return problem;
    }

    @ExceptionHandler
    ProblemDetail tamperingRefused(TamperingRefusedException e) {
        return Problems.of(HttpStatus.UNPROCESSABLE_CONTENT, "tampering-refused", "Tampering refused", e);
    }
}
