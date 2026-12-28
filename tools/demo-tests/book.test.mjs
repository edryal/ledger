// Tests for the live demo's bookkeeping logic. Needs only Node.js 22 or newer:
//   node --test tools/demo-tests/*.test.mjs

import assert from "node:assert/strict";
import { test } from "node:test";

import {
    heldPayments, movesOf, openBook, OTHERS, OUTSIDE, ownership, post, refundablePayments,
} from "../../src/main/resources/demo/live/js/book.js";

const ACCOUNTS = [
    { id: "ana", name: "Ana", kind: "customer" },
    { id: "bob", name: "Bob", kind: "customer" },
    { id: "shop", name: "Coffee Shop", kind: "shop" },
    { id: "bank", name: "Bank", kind: "bank" },
    { id: "holds", name: "On hold", kind: "holds" },
    { id: "fees", name: "Fees", kind: "fees" },
];

let count = 0;

function entry(reference, debits, credits) {
    const side = (direction, amounts) => Object.entries(amounts)
        .map(([account_id, value]) => ({ account_id, direction, amount: { value, currency: "EUR" } }));
    return {
        id: `entry-${++count}`,
        reference,
        description: "Coffee beans",
        posted_at: "2026-12-28T10:00:00Z",
        postings: [...side("DEBIT", debits), ...side("CREDIT", credits)],
    };
}

const deposit = (account, cents) => entry("transfer:t", { bank: cents }, { [account]: cents });
const authorize = (id, account, cents) => entry(`payment:${id}:authorize`, { [account]: cents }, { holds: cents });
const capture = (id, cents, fee) => entry(`payment:${id}:capture`, { holds: cents }, { shop: cents - fee, fees: fee });
const giveBack = (id, action, account, cents) => entry(`payment:${id}:${action}`, { holds: cents }, { [account]: cents });

const refund = (id, number, account, cents) => entry(`payment:${id}:refund:${number}`, { shop: cents }, { [account]: cents });

const bookWith = (...entries) => post(openBook(ACCOUNTS), entries).book;
const balances = (book) => Object.fromEntries([...book.balances].filter(([, cents]) => cents !== 0));

test("a new book is empty and balanced", () => {
    const book = openBook(ACCOUNTS);
    assert.deepEqual(balances(book), {});
    assert.deepEqual(book.entries, []);
    assert.deepEqual(heldPayments(book), []);
    assert.equal(ownership(book).bank, 0);
});

test("a deposit increases the bank and the wallet", () => {
    const book = bookWith(deposit("ana", 10000));
    assert.deepEqual(balances(book), { ana: 10000, bank: 10000 });
    assert.equal(book.debits, 10000);
    assert.equal(book.credits, 10000);
});

test("authorizing moves the money into holds", () => {
    const book = bookWith(deposit("ana", 10000), authorize("p1", "ana", 2599));
    assert.deepEqual(balances(book), { ana: 7401, bank: 10000, holds: 2599 });
    assert.deepEqual(heldPayments(book), [
        { id: "p1", customerId: "ana", amount: 2599, description: "Coffee beans", status: "AUTHORIZED", slot: 0 },
    ]);
});

test("capturing pays the shop and the fee", () => {
    const book = bookWith(deposit("ana", 10000), authorize("p1", "ana", 2599), capture("p1", 2599, 61));
    assert.deepEqual(balances(book), { ana: 7401, bank: 10000, shop: 2538, fees: 61 });
    assert.deepEqual(heldPayments(book), []);
    assert.equal(book.payments.get("p1").status, "CAPTURED");
});

for (const [action, status] of [["void", "VOIDED"], ["expire", "EXPIRED"]]) {
    test(`${action} gives the money back`, () => {
        const book = bookWith(deposit("ana", 10000), authorize("p1", "ana", 2599), giveBack("p1", action, "ana", 2599));
        assert.deepEqual(balances(book), { ana: 10000, bank: 10000 });
        assert.deepEqual(heldPayments(book), []);
        assert.equal(book.payments.get("p1").status, status);
    });
}

test("a refund moves money from the shop to the customer, and the payment stays refundable", () => {
    const refund = entry("payment:p1:refund:1", { shop: 1000 }, { ana: 1000 });
    const book = bookWith(deposit("ana", 10000), authorize("p1", "ana", 2599), capture("p1", 2599, 61), refund);
    assert.deepEqual(balances(book), { ana: 8401, bank: 10000, shop: 1538, fees: 61 });
    assert.equal(book.payments.get("p1").status, "PARTIALLY_REFUNDED");
});

test("a withdrawal decreases the bank and the wallet", () => {
    const book = bookWith(deposit("ana", 10000), entry("transfer:t", { ana: 4000 }, { bank: 4000 }));
    assert.deepEqual(balances(book), { ana: 6000, bank: 6000 });
});

test("held payments keep the order they came in", () => {
    const book = bookWith(authorize("p1", "ana", 100), authorize("p2", "bob", 200), authorize("p3", "ana", 300));
    assert.deepEqual(heldPayments(post(book, [capture("p2", 200, 10)]).book).map((payment) => payment.id), ["p1", "p3"]);
});

test("an entry is only counted once, also within one batch", () => {
    const once = deposit("ana", 10000);
    const first = post(openBook(ACCOUNTS), [once, once]);
    assert.equal(first.added.length, 1);
    const again = post(first.book, [once]);
    assert.deepEqual(again.added, []);
    assert.deepEqual(balances(again.book), { ana: 10000, bank: 10000 });
    assert.equal(again.book.entries.length, 1);
});

test("entries of other economies are left out", () => {
    const { book, added } = post(openBook(ACCOUNTS), [deposit("stranger", 500), authorize("p9", "stranger", 100)]);
    assert.deepEqual(added, []);
    assert.deepEqual(balances(book), {});
});

test("a stranger who pays the shop shows up as others, and the bars stay equal", () => {
    const book = bookWith(entry("transfer:t", { stranger: 700 }, { shop: 700 }));
    assert.deepEqual(balances(book), { shop: 700, [OTHERS]: -700 });
    const { bank, owners } = ownership(book);
    assert.equal(owners.reduce((sum, owner) => sum + owner.amount, 0), bank);
});

test("posting returns a new book and leaves the old one as it was", () => {
    const before = bookWith(deposit("ana", 10000));
    post(before, [authorize("p1", "ana", 2599)]);
    assert.deepEqual(balances(before), { ana: 10000, bank: 10000 });
    assert.equal(before.entries.length, 1);
    assert.equal(before.payments.size, 0);
    assert.equal(before.debits, 10000);
});

test("a payment on hold keeps its slot when others leave, and a new one takes the first free slot", () => {
    const slots = (book) => Object.fromEntries(heldPayments(book).map((payment) => [payment.id, payment.slot]));
    let book = bookWith(authorize("p1", "ana", 100), authorize("p2", "bob", 200), authorize("p3", "ana", 300));
    assert.deepEqual(slots(book), { p1: 0, p2: 1, p3: 2 });
    book = post(book, [capture("p1", 100, 10), giveBack("p2", "void", "bob", 200)]).book;
    assert.deepEqual(slots(book), { p3: 2 });
    book = post(book, [authorize("p4", "ana", 100), authorize("p5", "ana", 100), authorize("p6", "ana", 100)]).book;
    assert.deepEqual(slots(book), { p3: 2, p4: 0, p5: 1, p6: 3 });
});

test("a deposit comes from outside, into the bank and into the wallet", () => {
    assert.deepEqual(movesOf(openBook(ACCOUNTS), deposit("ana", 500)), [
        { from: OUTSIDE, to: "bank", amount: 500 },
        { from: OUTSIDE, to: "ana", amount: 500 },
    ]);
});

test("a withdrawal goes outside, from the bank and from the wallet", () => {
    assert.deepEqual(movesOf(openBook(ACCOUNTS), entry("transfer:t", { ana: 500 }, { bank: 500 })), [
        { from: "ana", to: OUTSIDE, amount: 500 },
        { from: "bank", to: OUTSIDE, amount: 500 },
    ]);
});

test("inside the ledger, money moves from the account that gets less to the one that gets more", () => {
    const book = openBook(ACCOUNTS);
    assert.deepEqual(movesOf(book, authorize("p1", "ana", 500)), [{ from: "ana", to: "holds", amount: 500 }]);
    assert.deepEqual(movesOf(book, capture("p1", 2599, 61)), [
        { from: "holds", to: "shop", amount: 2538 },
        { from: "holds", to: "fees", amount: 61 },
    ]);
});

test("several accounts on both sides are matched until nothing is left", () => {
    const many = entry("transfer:t", { ana: 300, bob: 200 }, { shop: 400, fees: 100 });
    assert.deepEqual(movesOf(openBook(ACCOUNTS), many), [
        { from: "ana", to: "shop", amount: 300 },
        { from: "bob", to: "shop", amount: 100 },
        { from: "bob", to: "fees", amount: 100 },
    ]);
});

test("the bank always equals what everyone owns, whatever happens", () => {
    let book = openBook(ACCOUNTS);
    // A simple repeatable random sequence, so a failure can be reproduced.
    let seed = 42;
    const random = (limit) => (seed = (seed * 1103515245 + 12345) % 2147483648) % limit;
    for (let i = 0; i < 500; i++) {
        const customer = ["ana", "bob"][random(2)];
        const cents = 100 + random(5000);
        const entries = [deposit(customer, cents), authorize(`p${i}`, customer, cents)];
        entries.push([capture(`p${i}`, cents, 1 + random(99)), giveBack(`p${i}`, "void", customer, cents)][random(2)]);
        book = post(book, entries.slice(0, 1 + random(3))).book;
        const { bank, owners } = ownership(book);
        assert.equal(owners.reduce((sum, owner) => sum + owner.amount, 0), bank);
        assert.equal(book.debits, book.credits);
    }
});

test("a captured payment can be refunded, the one captured last is first", () => {
    const book = bookWith(
        deposit("ana", 10000), authorize("p1", "ana", 2599), authorize("p2", "ana", 490), authorize("p3", "ana", 280),
        capture("p2", 490, 32), capture("p1", 2599, 61));
    assert.deepEqual(refundablePayments(book).map(({ id, amount, fee, refunded }) => [id, amount, fee, refunded]),
        [["p1", 2599, 61, 0], ["p2", 490, 32, 0]]);
});

test("refunds add up, and a fully refunded payment is gone from the list", () => {
    let book = bookWith(deposit("ana", 10000), authorize("p1", "ana", 2599), capture("p1", 2599, 61),
        authorize("p2", "ana", 2599), capture("p2", 2599, 61), refund("p1", 1, "ana", 1000));
    assert.deepEqual(balances(book), { ana: 5802, shop: 4076, fees: 122, bank: 10000 });
    assert.deepEqual([book.payments.get("p1").status, book.payments.get("p1").refunded], ["PARTIALLY_REFUNDED", 1000]);
    assert.deepEqual(refundablePayments(book).map((payment) => payment.id), ["p2", "p1"]);

    book = post(book, [refund("p1", 2, "ana", 1599)]).book;
    assert.deepEqual([book.payments.get("p1").status, book.payments.get("p1").refunded], ["REFUNDED", 2599]);
    assert.deepEqual(refundablePayments(book).map((payment) => payment.id), ["p2"]);
    assert.equal(ownership(book).bank, 10000);
});

test("a refund moves money from the shop to the customer", () => {
    const back = refund("p1", 1, "ana", 1000);
    assert.deepEqual(movesOf(bookWith(back), back), [{ from: "shop", to: "ana", amount: 1000 }]);
});

test("payments on hold, voided or expired can't be refunded", () => {
    const book = bookWith(deposit("ana", 10000), authorize("p1", "ana", 100), authorize("p2", "ana", 100),
        giveBack("p2", "void", "ana", 100), authorize("p3", "ana", 100), giveBack("p3", "expire", "ana", 100));
    assert.deepEqual(refundablePayments(book), []);
    assert.deepEqual(["p2", "p3"].map((id) => book.payments.get(id).status), ["VOIDED", "EXPIRED"]);
});
