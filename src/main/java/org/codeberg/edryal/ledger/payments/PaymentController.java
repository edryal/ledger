package org.codeberg.edryal.ledger.payments;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.codeberg.edryal.ledger.bookkeeping.AccountId;
import org.codeberg.edryal.ledger.common.idempotency.Idempotency;
import org.codeberg.edryal.ledger.common.web.AmountBody;
import org.codeberg.edryal.ledger.common.web.MoneyBody;
import org.codeberg.edryal.ledger.merchants.Merchant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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

    record RefundRequest(@Valid @NotNull AmountBody amount) {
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

    record RefundResponse(UUID id, UUID paymentId, MoneyBody amount, Instant createdAt) {
    }

    record RefundListResponse(List<RefundResponse> data) {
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

    @PostMapping("/{id}/capture")
    ResponseEntity<PaymentResponse> capture(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = Idempotency.HEADER, required = false) String key,
            @PathVariable UUID id) {
        Merchant merchant = authentication.merchant(authorization);
        String clientId = "merchant:" + merchant.id();

        // The operation contains the payment ID, so a key reused on another payment is refused. There is no body.
        String operation = "POST /v1/payments/" + id + "/capture";

        return idempotency.execute(clientId, key, operation, null, PaymentResponse.class, () -> {
            Payment payment = service.capture(merchant, new PaymentId(id));
            return ResponseEntity.ok(toResponse(payment));
        });
    }

    @PostMapping("/{id}/void")
    ResponseEntity<PaymentResponse> voidAuthorization(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = Idempotency.HEADER, required = false) String key,
            @PathVariable UUID id) {
        Merchant merchant = authentication.merchant(authorization);
        String clientId = "merchant:" + merchant.id();

        // The operation contains the payment ID, so a key reused on another payment is refused. There is no body.
        String operation = "POST /v1/payments/" + id + "/void";

        return idempotency.execute(clientId, key, operation, null, PaymentResponse.class, () -> {
            Payment payment = service.voidAuthorization(merchant, new PaymentId(id));
            return ResponseEntity.ok(toResponse(payment));
        });
    }

    @PostMapping("/{id}/refunds")
    ResponseEntity<RefundResponse> refund(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(name = Idempotency.HEADER, required = false) String key,
            @PathVariable UUID id,
            @Valid @RequestBody RefundRequest request) {
        Merchant merchant = authentication.merchant(authorization);
        String clientId = "merchant:" + merchant.id();
        String operation = "POST /v1/payments/" + id + "/refunds";

        return idempotency.execute(clientId, key, operation, request, RefundResponse.class, () -> {
            Refund refund = service.refund(merchant, new PaymentId(id), request.amount().toMoney());
            return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(id, refund));
        });
    }

    @GetMapping("/{id}/refunds")
    RefundListResponse refunds(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable UUID id) {
        Merchant merchant = authentication.merchant(authorization);
        List<RefundResponse> refunds = service.refunds(merchant, new PaymentId(id))
                .stream()
                .map(refund -> toResponse(id, refund))
                .toList();
        return new RefundListResponse(refunds);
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

    private static RefundResponse toResponse(UUID paymentId, Refund refund) {
        return new RefundResponse(refund.id().value(), paymentId, MoneyBody.from(refund.amount()), refund.createdAt());
    }
}
