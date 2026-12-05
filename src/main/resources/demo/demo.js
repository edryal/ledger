// The ledger demo dashboard. Every action is a real request to the running app: the public /v1 API, plus a few
// /demo/api endpoints that exist only with the demo profile. The page polls the ledger and shows what changed.

const params = new URLSearchParams(location.search);
// ?speed=2 halves every pause, for quick runs. The recording uses the default.
const speed = Number(params.get("speed") || 1);
const pollMillis = 500;

// Everything the page knows about, by account ID: {name, kind, element, lastBalance}.
const accounts = new Map();
// Payments the page created, by payment ID: {customerName, element, lastStatus}.
const payments = new Map();
const seenEntries = new Set();
const cast = {};
let merchant = null;
let refreshing = false;

// Read by the recording script, which waits for "done" and fails on "failed".
// timeline holds when each scene started and ended (Date.now()), so the recording can cut one clip per scene.
const demoState = { scenesDone: [], failures: [], timeline: [] };
window.demoState = demoState;

// ---------- HTTP ----------

async function api(method, path, { body, apiKey, idempotencyKey, expect } = {}) {
    const headers = {};
    if (body !== undefined) headers["Content-Type"] = "application/json";
    if (apiKey) headers["Authorization"] = "Bearer " + apiKey;
    if (idempotencyKey) headers["Idempotency-Key"] = idempotencyKey;

    const response = await fetch(path, {
        method,
        headers,
        body: body === undefined ? undefined : JSON.stringify(body),
    });
    const text = await response.text();
    const json = text ? JSON.parse(text) : null;
    if (method !== "GET") logRequest(method, path, response.status);
    if (expect !== undefined && response.status !== expect) {
        throw new Error(`${method} ${path} answered ${response.status}, expected ${expect}: ${text}`);
    }
    return { status: response.status, body: json, headers: response.headers };
}

function logRequest(method, path, status) {
    const log = document.getElementById("request-log");
    const outcome = status < 400 ? "ok" : "fail";
    log.innerHTML = `<span class="method">${method}</span> ${path} <span class="${outcome}">${status}</span>`;
}

const newKey = () => crypto.randomUUID();

// ---------- Money ----------

function formatMoney(money) {
    const sign = money.value < 0 ? "-" : "";
    const units = Math.abs(money.value);
    return `${sign}${Math.floor(units / 100)}.${String(units % 100).padStart(2, "0")} ${money.currency}`;
}

const eur = (cents) => ({ value: cents, currency: "EUR" });

// ---------- Narration and pacing ----------

function narrate(title, text) {
    document.getElementById("narration-title").textContent = title;
    document.getElementById("narration-text").textContent = text;
}

const pause = (millis) => new Promise((resolve) => setTimeout(resolve, millis / speed));

async function waitUntil(condition, timeoutMillis, what) {
    const deadline = Date.now() + timeoutMillis;
    while (Date.now() < deadline) {
        if (await condition()) return;
        await new Promise((resolve) => setTimeout(resolve, 200));
    }
    throw new Error("timed out waiting for " + what);
}

// ---------- Setup: the cast ----------

async function openWallet(name, depositCents) {
    const opened = await api("POST", "/v1/accounts", {
        body: { type: "CUSTOMER_WALLET", currency: "EUR", owner_id: crypto.randomUUID() },
        expect: 201,
    });
    const id = opened.body.id;
    trackAccount(id, name, "customer wallet", "customer");
    if (depositCents > 0) {
        await api("POST", "/v1/deposits", {
            body: { account_id: id, amount: eur(depositCents) },
            idempotencyKey: newKey(),
            expect: 201,
        });
    }
    return id;
}

async function setUp() {
    narrate("Setting up", "A coffee shop signs up (fee 1.4% + 0.25 EUR), and two customers deposit 100.00 EUR each.");
    const created = await api("POST", "/v1/merchants", {
        body: { name: "Coffee Shop", currency: "EUR", fee_basis_points: 140, fee_fixed: 25 },
        expect: 201,
    });
    merchant = { id: created.body.id, apiKey: created.body.api_key, balanceAccountId: created.body.balance_account_id };
    trackAccount(merchant.balanceAccountId, "Coffee Shop", "merchant balance", "merchant");
    cast.ana = await openWallet("Ana", 10000);
    cast.bob = await openWallet("Bob", 10000);
    await refresh();
}

// ---------- Scenes ----------

async function authorize(customerId, customerName, cents, description) {
    const response = await api("POST", "/v1/payments", {
        body: { customer_account_id: customerId, amount: eur(cents), description },
        apiKey: merchant.apiKey,
        idempotencyKey: newKey(),
        expect: 201,
    });
    trackPayment(response.body.id, customerName);
    return response.body;
}

async function paymentAction(paymentId, action, body, expectedStatus) {
    return api("POST", `/v1/payments/${paymentId}/${action}`, {
        body,
        apiKey: merchant.apiKey,
        idempotencyKey: newKey(),
        expect: expectedStatus,
    });
}

async function lifecycleScene() {
    narrate("1. Authorize", "Ana buys coffee beans for 25.99. The money leaves her wallet and waits in the platform's holds account.");
    const payment = await authorize(cast.ana, "Ana", 2599, "Coffee beans");
    await pause(2500);

    narrate("2. Capture", "The shop ships the order. One entry, three postings: holds pays 25.38 to the shop and 0.61 to platform fees.");
    await paymentAction(payment.id, "capture", undefined, 200);
    await pause(2500);

    narrate("3. Partial refund", "One bag arrived damaged. The shop refunds 10.00 to Ana. The fee is not returned.");
    await paymentAction(payment.id, "refunds", { amount: eur(1000) }, 201);
    await pause(2500);

    narrate("4. Void", "Bob orders a cake for 12.00, then cancels before it's captured. The hold goes straight back to him.");
    const cake = await authorize(cast.bob, "Bob", 1200, "Cake");
    await pause(1800);
    await paymentAction(cake.id, "void", undefined, 200);
    await pause(2200);
}

async function doubleSpendScene() {
    const carolId = await openWallet("Carol", 10000);
    narrate("No double spending", "Carol has 100.00. 50 payments of 10.00 arrive at the same instant, sent by the server on 50 threads.");
    await pause(1800);
    showBurstGrid("50 concurrent payments of 10.00", 50);

    const burst = await api("POST", "/demo/api/payment-bursts", {
        body: { api_key: merchant.apiKey, customer_account_id: carolId, amount: eur(1000), count: 50, same_idempotency_key: false },
        expect: 200,
    });
    await revealBurst(burst.body.results, (result) => result.payment_status === "AUTHORIZED" ? "authorized" : "declined");

    const authorized = burst.body.results.filter((result) => result.payment_status === "AUTHORIZED").length;
    await refresh();
    const balance = accounts.get(carolId).lastBalance;
    setBurstSummary(`${authorized} authorized, ${50 - authorized} declined, in ${burst.body.elapsed_millis} ms. Carol's balance: ${formatMoney(balance)}.`);
    narrate("No double spending", `Row locks put the 50 requests in line on Carol's balance. Exactly ${authorized} fit, the wallet ends at ${formatMoney(balance)}, never below.`);
    if (authorized !== 10 || balance.value !== 0) throw new Error(`expected 10 authorized and 0.00 left, got ${authorized} and ${formatMoney(balance)}`);
    await pause(4000);
}

async function retryStormScene() {
    narrate("Retry storm", "A flaky network makes the shop's client send the same payment 20 times at once, all with the same Idempotency-Key.");
    await pause(1800);
    showBurstGrid("20 retries of one payment", 20);

    const burst = await api("POST", "/demo/api/payment-bursts", {
        body: { api_key: merchant.apiKey, customer_account_id: cast.bob, amount: eur(1500), count: 20, same_idempotency_key: true },
        expect: 200,
    });
    await revealBurst(burst.body.results, (result) => result.http_status !== 201 ? "error" : result.replayed ? "replayed" : "created");

    const ids = new Set(burst.body.results.map((result) => result.payment_id));
    const replayed = burst.body.results.filter((result) => result.replayed).length;
    trackPayment([...ids][0], "Bob");
    await refresh();
    setBurstSummary(`${20 - replayed} created, ${replayed} replayed with Idempotent-Replayed: true. Distinct payment IDs: ${ids.size}.`);
    narrate("Retry storm", "One request did the work. The other 19 waited for it and got the same stored response. Bob is charged once.");
    if (ids.size !== 1 || replayed !== 19) throw new Error(`expected 1 payment and 19 replays, got ${ids.size} and ${replayed}`);
    await pause(4000);
}

async function tamperScene() {
    narrate("Tamper detection", "Someone edits the database by hand and adds 1000.00 to Ana's stored balance. Her postings don't change.");
    await pause(2000);
    await api("POST", `/demo/api/ledger/accounts/${cast.ana}/tamper`, { body: { amount: 100000 }, expect: 200 });
    let repaired = false;
    try {
        await waitUntil(async () => (await health()).ledger === "DOWN", 5000, "the ledger check to go DOWN");
        narrate("Caught", "The integrity check sums every account's postings and compares. Ana's stored balance no longer matches: the ledger is DOWN.");
        await pause(4000);

        narrate("Repair", "The journal is the truth and the balance is only a copy. Rebuilding it from the postings fixes it.");
        await api("POST", `/demo/api/ledger/accounts/${cast.ana}/repair`, { expect: 200 });
        repaired = true;
    } finally {
        // If anything above failed, the database must not stay tampered.
        if (!repaired) await api("POST", `/demo/api/ledger/accounts/${cast.ana}/repair`);
    }
    await waitUntil(async () => (await health()).ledger === "UP", 5000, "the ledger check to go UP");
    await pause(3000);

    narrate("Rewrite history?", "Next try: multiply the amounts of the latest journal entry by 100.");
    await pause(1800);
    const latest = await api("GET", "/v1/journal-entries?limit=1", { expect: 200 });
    const refused = await api("POST", `/demo/api/ledger/journal-entries/${latest.body.data[0].id}/rewrite`, { expect: 409 });
    narrate("Refused by the database", `A trigger rejects every UPDATE and DELETE on postings: "${refused.body.detail}"`);
    await pause(4000);
}

async function expiryScene() {
    narrate("Expiry", "Bob authorizes 9.50 but the shop never captures it. Authorizations expire after 7 days.");
    const payment = await authorize(cast.bob, "Bob", 950, "Forgotten order");
    await pause(2200);

    narrate("Fast-forward", "The demo moves this payment's 7 days to now. The background job runs every 2 seconds here, every minute normally.");
    await api("POST", `/demo/api/payments/${payment.id}/fast-forward`, { expect: 200 });
    await waitUntil(async () => payments.get(payment.id).lastStatus === "EXPIRED", 10000, "the payment to expire");
    narrate("Expired", "The job released the hold: the 9.50 went back to Bob, and holds still equal open authorizations.");
    await pause(3500);
}

const scenes = [
    { name: "Payment lifecycle", run: lifecycleScene },
    { name: "No double spending", run: doubleSpendScene },
    { name: "Retry storm", run: retryStormScene },
    { name: "Tamper detection", run: tamperScene },
    { name: "Expiry", run: expiryScene },
];

// ---------- Burst grid ----------

function showBurstGrid(title, count) {
    document.getElementById("burst").hidden = false;
    document.getElementById("burst-title").textContent = title;
    document.getElementById("burst-summary").textContent = "";
    const grid = document.getElementById("burst-grid");
    grid.innerHTML = "";
    for (let i = 0; i < count; i++) {
        const cell = document.createElement("div");
        cell.className = "burst-cell";
        grid.appendChild(cell);
    }
}

// Lights the cells in the order the responses arrived.
async function revealBurst(results, classify) {
    const cells = document.getElementById("burst-grid").children;
    const inArrivalOrder = [...results].sort((first, second) => first.finished_millis - second.finished_millis);
    for (let i = 0; i < inArrivalOrder.length; i++) {
        cells[i].classList.add(classify(inArrivalOrder[i]));
        await pause(60);
    }
}

function setBurstSummary(text) {
    document.getElementById("burst-summary").textContent = text;
}

// ---------- Live views ----------

function trackAccount(id, name, kind, style) {
    if (accounts.has(id)) return;
    const element = document.createElement("div");
    element.className = "card " + style;
    element.innerHTML = `<div class="name"></div><div class="kind"></div><div class="balance">-</div>`;
    element.querySelector(".name").textContent = name;
    element.querySelector(".kind").textContent = kind;
    document.getElementById("account-cards").appendChild(element);
    accounts.set(id, { name, kind, element, lastBalance: null });
}

function trackPayment(id, customerName) {
    if (payments.has(id)) return;
    const row = document.createElement("tr");
    row.innerHTML = `<td class="id"></td><td></td><td></td><td></td><td></td><td></td>`;
    row.cells[0].textContent = id.slice(0, 8);
    row.cells[1].textContent = customerName;
    document.getElementById("payment-rows").prepend(row);
    payments.set(id, { customerName, element: row, lastStatus: null });
}

function showBalance(id, balance) {
    const account = accounts.get(id);
    if (account.lastBalance !== null && account.lastBalance.value !== balance.value) flash(account.element);
    account.lastBalance = balance;
    account.element.querySelector(".balance").textContent = formatMoney(balance);
}

function flash(element) {
    element.classList.add("flash");
    setTimeout(() => element.classList.remove("flash"), 700);
}

async function refreshSystemAccounts() {
    const response = await api("GET", "/v1/system-accounts");
    for (const line of response.body.data) {
        if (line.balance.currency !== "EUR") continue;
        trackAccount(line.account_id, "platform " + line.account.toLowerCase(), line.code, "system");
        showBalance(line.account_id, line.balance);
    }
}

async function refreshTrackedAccounts() {
    const ids = [...accounts.entries()].filter(([, account]) => !account.kind.startsWith("platform.")).map(([id]) => id);
    await Promise.all(ids.map(async (id) => {
        const response = await api("GET", "/v1/accounts/" + id);
        if (response.status === 200) showBalance(id, response.body.balance);
    }));
}

async function refreshPayments() {
    await Promise.all([...payments.keys()].map(async (id) => {
        const response = await api("GET", "/v1/payments/" + id, { apiKey: merchant.apiKey });
        if (response.status !== 200) return;
        const payment = response.body;
        const tracked = payments.get(id);
        const cells = tracked.element.cells;
        cells[2].textContent = formatMoney(payment.amount);
        cells[3].textContent = formatMoney(payment.fee);
        cells[4].textContent = payment.refunded.value ? formatMoney(payment.refunded) : "-";
        cells[5].innerHTML = `<span class="status ${payment.status}">${payment.status}</span>`;
        if (tracked.lastStatus !== null && tracked.lastStatus !== payment.status) flash(tracked.element);
        tracked.lastStatus = payment.status;
    }));
}

async function refreshJournal() {
    const response = await api("GET", "/v1/journal-entries?limit=7");
    const container = document.getElementById("journal-entries");
    let allBalanced = true;
    const elements = response.body.data.map((entry) => {
        const element = entryElement(entry);
        if (element.dataset.balanced !== "true") allBalanced = false;
        return element;
    });
    container.replaceChildren(...elements);
    setCheck("check-balanced", allBalanced);
}

function entryElement(entry) {
    const element = document.createElement("div");
    element.className = "entry";
    // Only new entries slide in. Known ones are redrawn without the animation.
    if (seenEntries.has(entry.id)) element.style.animation = "none";
    seenEntries.add(entry.id);

    let debits = 0;
    let credits = 0;
    const rows = entry.postings.map((posting) => {
        const isDebit = posting.direction === "DEBIT";
        if (isDebit) debits += posting.amount.value; else credits += posting.amount.value;
        const name = accounts.get(posting.account_id)?.name ?? posting.account_id.slice(0, 8);
        const amount = formatMoney(posting.amount);
        return `<tr class="${isDebit ? "debit" : "credit"}"><td class="account">${escapeHtml(name)}</td>`
            + `<td class="amount debit">${isDebit ? amount : ""}</td><td class="amount credit">${isDebit ? "" : amount}</td></tr>`;
    });
    const balanced = debits === credits;
    element.dataset.balanced = String(balanced);
    const time = new Date(entry.posted_at).toLocaleTimeString();
    const total = formatMoney({ value: debits, currency: entry.postings[0].amount.currency });
    element.innerHTML = `
        <div class="head"><span class="reference">${escapeHtml(entry.reference)}</span><span class="time">${time}</span></div>
        <div class="description">${escapeHtml(entry.description)}</div>
        <table>${rows.join("")}</table>
        <div class="balanced ${balanced ? "" : "unbalanced"}">Dr ${total} ${balanced ? "=" : "!="} Cr</div>`;
    return element;
}

function escapeHtml(text) {
    const element = document.createElement("span");
    element.textContent = text;
    return element.innerHTML;
}

async function health() {
    const response = await api("GET", "/actuator/health");
    const components = response.body.components;
    return {
        ledger: components.ledger.status,
        payments: components.payments.status,
        problems: [...(components.ledger.details?.problems ?? []), ...(components.payments.details?.problems ?? [])],
    };
}

async function refreshHealth() {
    const status = await health();
    setCheck("check-ledger", status.ledger === "UP");
    setCheck("check-payments", status.payments === "UP");

    const box = document.getElementById("problems");
    box.hidden = status.problems.length === 0;
    box.textContent = status.problems.join("\n");
    for (const [id, account] of accounts) {
        account.element.classList.toggle("tampered", status.problems.some((problem) => problem.includes(id)));
    }
}

function setCheck(id, healthy) {
    const element = document.getElementById(id);
    element.classList.toggle("up", healthy);
    element.classList.toggle("down", !healthy);
}

async function refresh() {
    if (refreshing) return;
    refreshing = true;
    try {
        await refreshSystemAccounts();
        await Promise.all([refreshTrackedAccounts(), refreshHealth(), merchant ? refreshPayments() : null]);
        // Last, so postings show account names.
        await refreshJournal();
    } catch (error) {
        console.error("refresh failed", error);
    } finally {
        refreshing = false;
    }
}

// ---------- Controls ----------

function setButtonsEnabled(enabled) {
    for (const button of document.querySelectorAll("button")) button.disabled = !enabled;
}

async function runScenes(selected) {
    setButtonsEnabled(false);
    document.body.dataset.status = "running";
    try {
        if (!merchant) await setUp();
        for (const scene of selected) {
            scene.button.className = "running";
            const startedAt = Date.now();
            try {
                await scene.run();
                demoState.timeline.push({ scene: scene.name, startedAt, endedAt: Date.now() });
                scene.button.className = "done";
                demoState.scenesDone.push(scene.name);
            } catch (error) {
                scene.button.className = "failed";
                demoState.failures.push(`${scene.name}: ${error.message}`);
                narrate("Scene failed", error.message);
                throw error;
            }
        }
        document.body.dataset.status = "done";
        if (selected.length > 1) narrate("That's the ledger", "Every entry balanced, every check green, and every number came from the running app.");
    } catch (error) {
        console.error(error);
        document.body.dataset.status = "failed";
    } finally {
        await refresh();
        setButtonsEnabled(true);
    }
}

function start() {
    const list = document.getElementById("scene-list");
    for (const scene of scenes) {
        const item = document.createElement("li");
        scene.button = document.createElement("button");
        scene.button.textContent = scene.name;
        scene.button.addEventListener("click", () => runScenes([scene]));
        item.appendChild(scene.button);
        list.appendChild(item);
    }
    document.getElementById("run-all").addEventListener("click", () => runScenes(scenes));

    refresh();
    setInterval(refresh, pollMillis);
    if (params.has("autoplay")) runScenes(scenes);
}

start();
