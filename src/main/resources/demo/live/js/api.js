// Every HTTP call the page makes. Nothing else in the page knows about URLs, headers or the API key.
import { MOST_LISTED } from "./webhooks.js";

export const loadEconomy = () => getOrThrow("/demo/api/economy");
export const loadSystemAccounts = async () => (await getOrThrow("/v1/system-accounts")).data;
export const startOver = () => send("POST", "/demo/api/economy");

async function getOrThrow(path) {
    const answer = await send("GET", path);
    if (!answer.ok) throw new Error(`GET ${path} answered ${answer.status}`);
    return answer.body;
}

/**
 * Follows the journal. The browser reconnects by itself when the connection drops, and then gets the history again.
 *
 * @param on {history(entries), entries(entries), lost()}
 */
export function followJournal(since, on) {
    const source = new EventSource("/demo/api/ledger/journal-feed?since=" + encodeURIComponent(since));
    source.addEventListener("history", (event) => on.history(JSON.parse(event.data)));
    source.addEventListener("entries", (event) => on.entries(JSON.parse(event.data)));
    source.addEventListener("error", () => on.lost());
    return source;
}

/**
 * What visitors can do, as the shop with this API key.
 *
 * @param onAnswer (answer) => void, called with every answer, see send
 */
export function shopApi(apiKey, onAnswer) {
    const call = reportingTo(onAnswer);
    const asShop = { apiKey };
    return {
        deposit: (accountId, cents) => call("POST", "/v1/deposits", {
            body: { account_id: accountId, amount: eur(cents), description: "Top up" },
        }),
        pay: (accountId, cents, description) => call("POST", "/v1/payments", {
            ...asShop,
            body: { customer_account_id: accountId, amount: eur(cents), description },
        }),
        payment: (paymentId) => call("GET", `/v1/payments/${paymentId}`, asShop),
        capture: (paymentId) => call("POST", `/v1/payments/${paymentId}/capture`, asShop),
        void: (paymentId) => call("POST", `/v1/payments/${paymentId}/void`, asShop),
        refund: (paymentId, cents) => call("POST", `/v1/payments/${paymentId}/refunds`, {
            ...asShop,
            body: { amount: eur(cents) },
        }),
    };
}

/**
 * The demo's tools for breaking things, see DemoLedgerController, BurstController and DemoTimeTravelController.
 *
 * @param onAnswer (answer) => void, called with every answer except those of the integrity check
 */
export function labApi(apiKey, onAnswer) {
    const call = reportingTo(onAnswer);
    return {
        health: () => send("GET", "/actuator/health"),
        account: (accountId) => call("GET", `/v1/accounts/${accountId}`),
        burst: (accountId, product, count, sameKey) => call("POST", "/demo/api/payment-bursts", {
            body: {
                api_key: apiKey,
                customer_account_id: accountId,
                amount: eur(product.cents),
                description: product.name,
                count,
                same_idempotency_key: sameKey,
            },
        }),
        forgeBalance: (accountId, cents) =>
            call("POST", `/demo/api/ledger/accounts/${accountId}/tamper`, { body: { amount: cents } }),
        repairBalance: (accountId) => call("POST", `/demo/api/ledger/accounts/${accountId}/repair`),
        rewriteEntry: (entryId) => call("POST", `/demo/api/ledger/journal-entries/${entryId}/rewrite`),
        skipWeek: (paymentId) => call("POST", `/demo/api/payments/${paymentId}/fast-forward`),
    };
}

/**
 * The shop's webhooks, and the demo's shop that receives them, see DemoShopController and DemoRetryNowController.
 *
 * @param onAnswer (answer) => void, called with every answer except those of the regular questions
 */
export function webhookApi({ api_key: apiKey, merchant_id: merchantId }, onAnswer) {
    const call = reportingTo(onAnswer);
    const asShop = { apiKey };
    return {
        shop: () => send("GET", "/demo/api/shop"),
        recent: () => send("GET", "/v1/webhook-deliveries?limit=50", asShop),
        pending: () => send("GET", `/v1/webhook-deliveries?status=PENDING&limit=${MOST_LISTED}`, asShop),
        setOnline: (online) => call("PUT", "/demo/api/shop/online", { body: { online } }),
        retryNow: () => call("POST", "/demo/api/webhook-deliveries/retry-now", asShop),
        sendAgain: (id) => call("POST", `/v1/webhook-deliveries/${id}/retry`, asShop),
        /** Like the ledger would, but with a signature that's only a guess. */
        fake: (cents) => call("POST", `/demo/api/shops/${merchantId}/webhooks`, {
            headers: { "Ledger-Signature": `t=${Math.floor(Date.now() / 1000)},v1=${randomHex(32)}` },
            body: {
                id: crypto.randomUUID(),
                type: "payment.captured",
                created_at: new Date().toISOString(),
                data: { payment_id: crypto.randomUUID(), amount: eur(cents) },
            },
        }),
    };
}

const randomHex = (bytes) => [...crypto.getRandomValues(new Uint8Array(bytes))]
    .map((byte) => byte.toString(16).padStart(2, "0")).join("");

const reportingTo = (onAnswer) => async (...request) => {
    const answer = await send(...request);
    onAnswer(answer);
    return answer;
};

const eur = (cents) => ({ value: cents, currency: "EUR" });

let requestCount = 0;

/**
 * Never throws. If the server can't be reached the status is 0.
 *
 * @returns {id, method, path, headers, sent, sentAt, status, ok, body, millis}, where sent is the request's body
 */
async function send(method, path, { apiKey, body, headers: more } = {}) {
    const headers = { ...more };
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (apiKey) headers["Authorization"] = "Bearer " + apiKey;
    if (method === "POST") headers["Idempotency-Key"] = crypto.randomUUID();

    const startedAt = performance.now();
    const answer = { id: ++requestCount, method, path, headers, sent: body, sentAt: new Date(), status: 0, ok: false, body: null, millis: 0 };
    try {
        const response = await fetch(path, { method, headers, body: body && JSON.stringify(body) });
        answer.status = response.status;
        answer.ok = response.ok;
        answer.body = await response.json().catch(() => null);
    } catch {
        // The server can't be reached. The answer already says so.
    }
    answer.millis = Math.round(performance.now() - startedAt);
    return answer;
}
