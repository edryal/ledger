package org.codeberg.edryal.ledger.payments;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.idempotency.Idempotency;
import org.codeberg.edryal.ledger.common.web.AmountBody;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.codeberg.edryal.ledger.merchants.Merchant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/v1/payments")
class PaymentController {

    private final PaymentService service;
    private final MerchantAuthentication authentication;
    private final Idempotency idempotency;

    PaymentController(PaymentService service, MerchantAuthentication authentication, Idempotency idempotency) {
        this.service = service;
        this.authentication = authentication;
        this.idempotency = idempotency;
    }

    record AuthorizeRequest(
            @NotNull UUID customerAccountId,
            @Valid @NotNull AmountBody amount,
            @Size(max = 255) String description) {
    }

    record PaymentResponse(
            UUID id,
            PaymentStatus status,
            UUID merchantId,
            UUID customerAccountId,
            MoneyBody amount,
            MoneyBody fee,
            MoneyBody net,
            MoneyBody refunded,
            String description,
            Instant createdAt,
            Instant expiresAt) {
    }

    @PostMapping
    ResponseEntity<PaymentResponse> authorize(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = Idempotency.HEADER, required = false) String key,
            @Valid @RequestBody AuthorizeRequest request) {
        Merchant merchant = authentication.merchant(authorization);
        String clientId = "merchant:" + merchant.id();

        return idempotency.execute(clientId, key, "POST /v1/payments", request, PaymentResponse.class, () -> {
            var customer = new AccountId(request.customerAccountId());
            Payment payment = service.authorize(merchant, customer, request.amount().toMoney(), request.description());
            URI location = URI.create("/v1/payments/" + payment.id());
            return ResponseEntity.created(location).body(toResponse(payment));
        });
    }

    @GetMapping("/{id}")
    PaymentResponse get(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable UUID id) {
        Merchant merchant = authentication.merchant(authorization);
        return toResponse(service.get(merchant, new PaymentId(id)));
    }

    private static PaymentResponse toResponse(Payment payment) {
        return new PaymentResponse(
                payment.id().value(),
                payment.status(),
                payment.merchantId().value(),
                payment.customerAccount().value(),
                MoneyBody.from(payment.amount()),
                MoneyBody.from(payment.fee()),
                MoneyBody.from(payment.net()),
                MoneyBody.from(payment.refunded()),
                payment.description(),
                payment.createdAt(),
                payment.expiresAt());
    }
}
