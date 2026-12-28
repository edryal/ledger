package org.codeberg.edryal.ledger.demo;

import org.codeberg.edryal.ledger.demo.DemoEconomy.Economy;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Demo only, see {@link DemoEconomy}. The answer includes the shop's API key, because the page acts as the shop.
 * Exists only with the {@code demo} profile.
 */
@RestController
@Profile("demo")
@RequestMapping("/demo/api/economy")
class DemoEconomyController {

    private final DemoEconomy economy;

    DemoEconomyController(DemoEconomy economy) {
        this.economy = economy;
    }

    @GetMapping
    Economy current() {
        return economy.current();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Economy startOver() {
        return economy.startOver();
    }
}
