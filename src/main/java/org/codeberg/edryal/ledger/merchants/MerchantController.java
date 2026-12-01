package org.codeberg.edryal.ledger.merchants;

import java.net.URI;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

import org.codeberg.edryal.ledger.common.Money;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/v1/merchants")
class MerchantController {

    private final MerchantService service;

    MerchantController(MerchantService service) {
        this.service = service;
    }

    record CreateMerchantRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull Currency currency,
            @Min(0) @Max(10_000) int feeBasisPoints,
            @PositiveOrZero long feeFixed) {
    }

    record MerchantResponse(
            UUID id,
            String name,
            Currency currency,
            UUID balanceAccountId,
            int feeBasisPoints,
            long feeFixed,
            Instant createdAt,
            String apiKey) {
    }

    @PostMapping
    ResponseEntity<MerchantResponse> create(@Valid @RequestBody CreateMerchantRequest request) {
        var feeSchedule = new FeeSchedule(request.feeBasisPoints(), Money.of(request.feeFixed(), request.currency()));
        CreatedMerchant created = service.create(request.name(), request.currency(), feeSchedule);

        URI location = URI.create("/v1/merchants/" + created.merchant().id());
        return ResponseEntity.created(location).body(toResponse(created.merchant(), created.apiKey()));
    }

    @GetMapping("/{id}")
    MerchantResponse get(@PathVariable UUID id) {
        return toResponse(service.get(new MerchantId(id)), null);
    }

    private static MerchantResponse toResponse(Merchant merchant, String apiKey) {
        return new MerchantResponse(
                merchant.id().value(),
                merchant.name(),
                merchant.currency(),
                merchant.balanceAccount().value(),
                merchant.feeSchedule().basisPoints(),
                merchant.feeSchedule().fixed().minorUnits(),
                merchant.createdAt(),
                apiKey);
    }
}
