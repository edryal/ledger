// Starts the live demo: loads the economy, follows the journal, and draws the page again after every change.
import { render } from "preact";

import { followJournal, labApi, loadEconomy, loadSystemAccounts, shopApi, startOver, webhookApi } from "./api.js";
import { App } from "./app.js";
import { movesOf, openBook, post } from "./book.js";
import { Coins } from "./coins.js";
import { html } from "./html.js";
import { addRequest } from "./requests.js";

const SYSTEM_ACCOUNTS = {
    CASH: { name: "Bank", kind: "bank" },
    HOLDS: { name: "On hold", kind: "holds" },
    FEES: { name: "Fees", kind: "fees" },
};

const root = document.getElementById("app");

async function start() {
    const [economy, systemAccounts] = await Promise.all([loadEconomy(), loadSystemAccounts()]);
    const coins = new Coins();
    let requests = [];
    const remember = (answer) => {
        requests = addRequest(requests, answer);
        draw();
    };
    const shop = shopApi(economy.shop.api_key, remember);
    const lab = labApi(economy.shop.api_key, remember);
    const webhookCalls = webhookApi(economy.shop, remember);
    let book = openBook(accountsOf(economy, systemAccounts));
    let connected = false;

    // The page is a function of the state. Preact compares the result with what's on screen and changes the rest.
    const draw = () => render(
        html`<${App} book=${book} connected=${connected} shop=${shop} lab=${lab} coins=${coins}
            webhookCalls=${webhookCalls} requests=${requests} onStartOver=${restart} />`, root);

    let firstHistory = true;
    followJournal(economy.since, {
        async history(entries) {
            // After a reconnect the server may have restarted, with a new economy.
            if (!firstHistory && (await loadEconomy()).shop.merchant_id !== economy.shop.merchant_id) {
                location.reload();
                return;
            }
            if (firstHistory) root.replaceChildren();
            firstHistory = false;
            connected = true;
            book = post(book, entries).book;
            draw();
        },
        entries(entries) {
            const result = post(book, entries);
            book = result.book;
            draw();
            coins.play(result.added.flatMap((entry) => movesOf(book, entry)));
        },
        lost() {
            connected = false;
            if (!firstHistory) draw();
        },
    });
}

function accountsOf(economy, systemAccounts) {
    return [
        ...economy.customers.map((customer) => ({ id: customer.account_id, name: customer.name, kind: "customer" })),
        { id: economy.shop.balance_account_id, name: economy.shop.name, kind: "shop" },
        ...systemAccounts
            .filter((line) => line.balance.currency === "EUR")
            .map((line) => ({ id: line.account_id, ...SYSTEM_ACCOUNTS[line.account] })),
    ];
}

async function restart() {
    const answer = await startOver();
    if (answer.ok) location.reload();
    return answer.ok;
}

start().catch((error) => {
    console.error(error);
    root.innerHTML = `<p class="loading">The demo can't start. Is the app running with the demo profile?</p>`;
});
