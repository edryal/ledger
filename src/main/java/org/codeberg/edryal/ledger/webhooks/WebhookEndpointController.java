package org.codeberg.edryal.ledger.webhooks;

import java.time.Instant;

import org.codeberg.edryal.ledger.merchants.Merchant;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The merchant's own webhook endpoint. One per merchant, so the path has no ID. {@code PUT} creates or replaces it,
 * which makes repeating the request harmless, so it needs no idempotency key.
 */
@RestController
@RequestMapping("/v1/webhook-endpoint")
class WebhookEndpointController {

    private final WebhookEndpoints endpoints;

    WebhookEndpointController(WebhookEndpoints endpoints) {
        this.endpoints = endpoints;
    }

    record EndpointRequest(@NotBlank @Size(max = 2048) String url) {
    }

    record EndpointResponse(String url, String secret, Instant createdAt, Instant updatedAt) {
    }

    @PutMapping
    EndpointResponse set(Merchant merchant, @Valid @RequestBody EndpointRequest request) {
        return toResponse(endpoints.set(merchant.id(), request.url()));
    }

    @GetMapping
    EndpointResponse get(Merchant merchant) {
        return toResponse(endpoints.get(merchant.id()));
    }

    @DeleteMapping
    ResponseEntity<Void> delete(Merchant merchant) {
        endpoints.delete(merchant.id());
        return ResponseEntity.noContent().build();
    }

    private static EndpointResponse toResponse(WebhookEndpoint endpoint) {
        return new EndpointResponse(
                endpoint.url().toString(),
                endpoint.secret(),
                endpoint.createdAt(),
                endpoint.updatedAt());
    }
}
