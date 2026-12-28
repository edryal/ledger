package org.codeberg.edryal.ledger.demo;

import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.common.web.AmountBody;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** Demo only, see {@link PaymentBurst}. Exists only with the {@code demo} profile. */
@RestController
@Profile("demo")
class BurstController {

    private final PaymentBurst burst;

    BurstController(PaymentBurst burst) {
        this.burst = burst;
    }

    record BurstRequest(
            @NotBlank String apiKey,
            @NotNull UUID customerAccountId,
            @Valid @NotNull AmountBody amount,
            String description,
            @Min(1) @Max(200) int count,
            boolean sameIdempotencyKey) {
    }

    record BurstResponse(List<PaymentBurst.Result> results, long elapsedMillis) {
    }

    @PostMapping("/demo/api/payment-bursts")
    BurstResponse run(@Valid @RequestBody BurstRequest request) throws Exception {
        PaymentBurst.Outcome outcome = burst.run(
                request.apiKey(),
                request.customerAccountId(),
                request.amount().toMoney(),
                request.description() == null ? "burst" : request.description(),
                request.count(),
                request.sameIdempotencyKey());
        return new BurstResponse(outcome.results(), outcome.elapsedMillis());
    }
}
