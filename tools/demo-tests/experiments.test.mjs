// Tests for the live demo's attempts to break the ledger. Needs only Node.js 22 or newer:
//   node --test tools/demo-tests/*.test.mjs

import assert from "node:assert/strict";
import { test } from "node:test";

import { openBook, post } from "../../src/main/resources/demo/live/js/book.js";
import {
    BURST, countOf, doubleRefundResult, doubleSpendPlan, doubleSpendResult, expiryResult, fakeWebhookResult, NO_PROBLEMS, problemsOf, purchasePlan, raceResult,
    refundPart, retryResult, rewriteResult, richestCustomer,
} from "../../src/main/resources/demo/live/js/experiments.js";
import { PRODUCTS } from "../../src/main/resources/demo/live/js/products.js";

const ACCOUNTS = [
    { id: "bank", name: "Bank", kind: "bank" },
    { id: "holds", name: "On hold", kind: "holds" },
    { id: "fees", name: "Fees", kind: "fees" },
    { id: "shop", name: "Shop", kind: "shop" },
    { id: "ana", name: "Ana", kind: "customer" },
    { id: "carol", name: "Carol", kind: "customer" },
];

let entryCount = 0;
function entry(reference, debits, credits) {
    const postings = (direction, amounts) => Object.entries(amounts)
        .map(([account_id, value]) => ({ account_id, direction, amount: { value, currency: "EUR" } }));
    return { id: `entry-${++entryCount}`, reference, postings: [...postings("DEBIT", debits), ...postings("CREDIT", credits)] };
}
const bookWith = (...entries) => post(openBook(ACCOUNTS), entries).book;
const wallets = (ana, carol) => bookWith(entry("transfer:a", { bank: ana }, { ana }), entry("transfer:c", { bank: carol }, { carol }));
const times = (count, result) => Array.from({ length: count }, () => ({ ...result }));
const PAID = { http_status: 201, payment_status: "AUTHORIZED", replayed: false };
const DECLINED = { http_status: 201, payment_status: "DECLINED", replayed: false };
const ERROR = { http_status: 500, payment_status: null, payment_id: null, replayed: false };
const PLAN = { customer: { id: "carol", name: "Carol", cents: 20000 }, product: { name: "Coffee beans", cents: 2599 } };

test("the richest customer is found by balance", () => {
    assert.deepEqual(richestCustomer(wallets(500, 20000)), { id: "carol", name: "Carol", cents: 20000 });
    assert.equal(richestCustomer(wallets(30000, 20000)).id, "ana");
});

test("a double spend always has purchases that fit and some that don't", () => {
    assert.deepEqual(doubleSpendPlan(wallets(500, 20000)), PLAN);
    for (const cents of [280, 300, 2000, 9999, 13999, 14000, 50_000, 129_950, 1_000_000, 1_744_999]) {
        const { customer, product } = doubleSpendPlan(wallets(1, cents));
        const fitting = Math.floor(customer.cents / product.cents);
        assert.ok(fitting >= 1 && fitting < BURST, `${fitting} fit with ${cents}`);
    }
});

test("without enough money, or with too much, there's no double spend", () => {
    assert.equal(doubleSpendPlan(openBook(ACCOUNTS)), null);
    assert.equal(doubleSpendPlan(wallets(1, 279)), null);
    assert.equal(doubleSpendPlan(wallets(1, 34900 * BURST)), null);
});

test("a purchase needs a customer who can pay it", () => {
    assert.equal(purchasePlan(wallets(1, 279)), null);
    assert.equal(purchasePlan(wallets(1, 280)).product.name, "Espresso");
    assert.equal(purchasePlan(wallets(1, 2598), PRODUCTS[2]), null);
    assert.equal(purchasePlan(wallets(1, 2599), PRODUCTS[2]).customer.id, "carol");
});

test("a double spend that's stopped counts what was spent", () => {
    const result = doubleSpendResult(PLAN, [...times(20, DECLINED), ...times(7, PAID), ...times(23, DECLINED)]);
    assert.equal(result.ok, true);
    assert.equal(result.text, "7 went through and 43 were declined. Together they cost €181.93, and Carol had €200.00.");
    assert.deepEqual(result.cells, [...Array(7).fill("paid"), ...Array(43).fill("declined")]);
});

test("a double spend that works, or fails in another way, isn't called a success", () => {
    assert.equal(doubleSpendResult(PLAN, [...times(8, PAID), ...times(42, DECLINED)]).ok, false);
    const withError = doubleSpendResult(PLAN, [...times(7, PAID), ERROR, ...times(42, DECLINED)]);
    assert.equal(withError.ok, false);
    assert.equal(withError.cells.at(-1), "failed");
});

test("retries make one payment", () => {
    const plan = { ...PLAN, product: PRODUCTS[0] };
    const first = { ...PAID, payment_id: "p1" };
    const repeated = { ...first, replayed: true };
    const result = retryResult(plan, [...times(3, repeated), first, ...times(46, repeated)]);
    assert.equal(result.ok, true);
    assert.equal(result.text, "1 payment was made, and 49 requests got the same answer again. Carol paid €2.80 once.");
    assert.deepEqual(result.cells, ["paid", ...Array(49).fill("repeated")]);

    assert.equal(retryResult(plan, [first, { ...PAID, payment_id: "p2" }]).ok, false);
    const declined = { ...DECLINED, payment_id: "p1" };
    assert.deepEqual(retryResult(plan, [declined, { ...declined, replayed: true }]), {
        ok: true,
        cells: ["repeated", "declined"],
        text: "1 payment was declined, and 1 requests got the same answer again. Carol paid nothing.",
    });
    assert.equal(retryResult(plan, [first, { ...repeated, payment_id: "p2" }]).ok, false);
    assert.equal(retryResult(plan, [first, repeated, ERROR]).ok, false);
});

test("of a capture and a void exactly one may work", () => {
    const answer = (status) => ({ status, ok: status === 200 });
    assert.match(raceResult(answer(200), answer(409)).text, /^The capture was first/);
    assert.match(raceResult(answer(409), answer(200)).text, /^The void was first/);
    assert.equal(raceResult(answer(200), answer(409)).ok, true);
    assert.equal(raceResult(answer(409), answer(200)).ok, true);
    for (const [capture, giveBack] of [[200, 200], [409, 409], [200, 500], [0, 200]]) {
        assert.equal(raceResult(answer(capture), answer(giveBack)).ok, false, `${capture} and ${giveBack}`);
    }
});

test("of two refunds that are too much together, exactly one may work", () => {
    const answers = (...statuses) => statuses.map((status) => ({ status }));
    assert.equal(refundPart(2599), 1560);
    assert.ok(PRODUCTS.every(({ cents }) => refundPart(cents) < cents && 2 * refundPart(cents) > cents));
    const text = (status) => `One refund went through, the other was refused with ${status}. `
        + "Carol paid €25.99 and got €15.60 back.";
    assert.deepEqual(doubleRefundResult(PLAN, answers(201, 409)), { ok: true, text: text(409) });
    assert.deepEqual(doubleRefundResult(PLAN, answers(422, 201)), { ok: true, text: text(422) });
    for (const statuses of [[201, 201], [409, 409], [201, 500], [0, 201]]) {
        assert.equal(doubleRefundResult(PLAN, answers(...statuses)).ok, false, statuses.join());
    }
});

test("only the database's refusal counts as a protected history", () => {
    const refusal = { type: "/problems/append-only", detail: "postings is append-only" };
    assert.deepEqual(rewriteResult({ status: 409, body: refusal }),
        { ok: true, text: "PostgreSQL refused:", quote: "postings is append-only" });
    assert.equal(rewriteResult({ status: 200, body: {} }).ok, false);
    assert.equal(rewriteResult({ status: 409, body: { type: "/problems/other" } }).ok, false);
    assert.equal(rewriteResult({ status: 0, body: null }).ok, false);
});

test("a fake webhook has to be refused", () => {
    assert.deepEqual(fakeWebhookResult({ status: 401, body: { detail: "wrong" } }),
        { ok: true, verdict: "Refused", text: "The shop answered 401:", quote: "wrong" });
    assert.equal(fakeWebhookResult({ status: 200, body: null }).ok, false);
});

test("the expiry result follows the book until all payments expired", () => {
    let book = bookWith(
        entry("transfer:c", { bank: 20000 }, { carol: 20000 }),
        entry("payment:p1:authorize", { carol: 280 }, { holds: 280 }),
        entry("payment:p2:authorize", { carol: 490 }, { holds: 490 }),
        entry("payment:p3:authorize", { carol: 100 }, { holds: 100 }));
    const ids = ["p1", "p2"];
    assert.equal(expiryResult(book, ids).text, "Waiting for 2 payments to expire...");
    book = post(book, [entry("payment:p1:expire", { holds: 280 }, { carol: 280 })]).book;
    assert.deepEqual(expiryResult(book, ids), { ok: true, waiting: true, text: "Waiting for 1 payment to expire..." });
    book = post(book, [entry("payment:p2:expire", { holds: 490 }, { carol: 490 })]).book;
    assert.deepEqual(expiryResult(book, ids), { ok: true, text: "2 payments expired, and €7.70 went back to the customers." });
});

test("a payment captured in the last moment isn't counted as expired", () => {
    const book = bookWith(
        entry("payment:p1:authorize", { carol: 280 }, { holds: 280 }),
        entry("payment:p1:capture", { holds: 280 }, { shop: 251, fees: 29 }));
    assert.equal(expiryResult(book, ["p1"]).text, "0 payments expired, and €0.00 went back to the customers.");
});

test("the integrity check's problems are read from the health answer", () => {
    const health = (ledger, payments) => ({ components: {
        ledger: { status: ledger ? "DOWN" : "UP", details: ledger && { problems: ledger } },
        payments: { status: payments ? "DOWN" : "UP", details: payments && { problems: payments } },
    } });
    const found = problemsOf(health(
        ["account 0b1c-7 has stored balance 102538 but postings sum to 2538", "entry x is unbalanced in EUR by 5"],
        ["holds EUR is 1.00 but open authorizations total 2.00"]));
    assert.deepEqual([...found.wrongBalances], [["0b1c-7", { stored: 102538, real: 2538 }]]);
    assert.deepEqual(found.others, ["entry x is unbalanced in EUR by 5", "holds EUR is 1.00 but open authorizations total 2.00"]);
    assert.equal(countOf(found), 3);
    assert.equal(countOf(problemsOf(health())), 0);
    assert.equal(countOf(problemsOf(null)), 0);
    assert.equal(countOf(NO_PROBLEMS), 0);
});
