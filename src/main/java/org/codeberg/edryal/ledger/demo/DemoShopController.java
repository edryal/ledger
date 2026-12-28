package org.codeberg.edryal.ledger.demo;

import java.time.Instant;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * The demo shop's webhook URL, and the switch to take it offline, see {@link DemoShop}. Exists only with the
 * {@code demo} profile.
 */
@RestController
@Profile("demo")
class DemoShopController {

    private final DemoShop shop;

    DemoShopController(DemoShop shop) {
        this.shop = shop;
    }

    record OnlineRequest(@NotNull Boolean online) {
    }

    @GetMapping("/demo/api/shop")
    DemoShop.State state() {
        return shop.state();
    }

    @PutMapping("/demo/api/shop/online")
    DemoShop.State setOnline(@Valid @RequestBody OnlineRequest request) {
        shop.setOnline(request.online());
        return shop.state();
    }

    @PostMapping("/demo/api/shops/{merchantId}/webhooks")
    ResponseEntity<ProblemDetail> receive(
            @PathVariable UUID merchantId,
            @RequestHeader(name = "Ledger-Signature", required = false) String signature,
            @RequestBody byte[] body) {
        return switch (shop.receive(merchantId, signature, body, Instant.now())) {
            case ACCEPTED -> ResponseEntity.ok().build();
            case OFFLINE -> refuse(HttpStatus.SERVICE_UNAVAILABLE, "The shop is offline");
            case UNKNOWN_SHOP -> refuse(HttpStatus.NOT_FOUND, "This shop doesn't exist anymore");
            case WRONG_SIGNATURE -> refuse(HttpStatus.UNAUTHORIZED, "The signature isn't from the ledger");
        };
    }

    private static ResponseEntity<ProblemDetail> refuse(HttpStatus status, String reason) {
        return ResponseEntity.of(ProblemDetail.forStatusAndDetail(status, reason)).build();
    }
}
