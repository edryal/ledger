// Tests for how the live demo describes webhooks. Needs only Node.js 22 or newer:
//   node --test tools/demo-tests/*.test.mjs

import assert from "node:assert/strict";
import { test } from "node:test";

import {
    countText, durationText, failing, MOST_LISTED, needAttention, progressOf, subjectOf,
} from "../../src/main/resources/demo/live/js/webhooks.js";

const NOW = Date.parse("2026-12-28T10:00:00Z");
const delivery = (status, attempts, seconds) =>
    ({ status, attempts, next_attempt_at: seconds === undefined ? null : new Date(NOW + seconds * 1000).toISOString() });

test("only webhooks that failed and will be tried again are waiting", () => {
    const deliveries = [
        delivery("PENDING", 0, 0), delivery("PENDING", 1, 30), delivery("PENDING", 4, 200), delivery("DELIVERED", 2),
        delivery("DEAD", 10), delivery("CANCELLED", 3),
    ];
    assert.deepEqual(failing(deliveries).map(({ attempts }) => attempts), [1, 4]);
});

test("waiting and given up webhooks need attention", () => {
    assert.equal(needAttention({ waiting: 0, deliveries: [delivery("DELIVERED", 2), delivery("PENDING", 0, 0)] }), false);
    assert.equal(needAttention({ waiting: 1, deliveries: [] }), true);
    assert.equal(needAttention({ waiting: 0, deliveries: [delivery("DELIVERED", 1), delivery("DEAD", 10)] }), true);
});

test("the progress says what happened and what's next", () => {
    const progress = (...args) => progressOf(delivery(...args), NOW);
    assert.deepEqual(progress("PENDING", 0, 0), { kind: "waiting", text: "Sending" });
    assert.deepEqual(progress("DELIVERED", 1), { kind: "delivered", text: "Delivered" });
    assert.deepEqual(progress("DELIVERED", 3), { kind: "delivered", text: "Delivered on try 3" });
    assert.deepEqual(progress("PENDING", 1, 28.2), { kind: "failed", text: "Failed 1x, next in 29 s" });
    assert.deepEqual(progress("PENDING", 4, 260), { kind: "failed", text: "Failed 4x, next in 4 min 20 s" });
    assert.deepEqual(progress("PENDING", 1, 0), { kind: "failed", text: "Failed 1x, trying again" });
    assert.deepEqual(progress("PENDING", 1, -1), { kind: "failed", text: "Failed 1x, trying again" });
    assert.deepEqual(progress("DEAD", 10), { kind: "failed", text: "Given up after 10 tries" });
    assert.deepEqual(progress("CANCELLED", 0), { kind: "over", text: "Cancelled" });
});

test("durations are short", () => {
    assert.deepEqual([1, 59, 60, 61, 3599, 3600, 15360].map(durationText),
        ["1 s", "59 s", "1 min", "1 min 1 s", "59 min 59 s", "1 h 0 min", "4 h 16 min"]);
});

test("the count is honest about what the API doesn't list", () => {
    assert.deepEqual([1, 2, MOST_LISTED - 1, MOST_LISTED].map(countText),
        ["1 webhook waits", "2 webhooks wait", "99 webhooks wait", "100 or more webhooks wait"]);
});

test("a webhook is described with the customer, the product and its own amount", () => {
    const book = {
        accounts: new Map([["ana", { name: "Ana" }]]),
        payments: new Map([["p1", { customerId: "ana", description: "Coffee beans" }]]),
    };
    const subject = (data) => subjectOf(book, { event: { data } });
    const amount = { value: 1000, currency: "EUR" };
    assert.equal(subject({ payment_id: "p1", amount }), "Ana: Coffee beans, €10.00");
    // Declined, so it's not in the journal.
    assert.equal(subject({ payment_id: "p2", customer_account_id: "ana", amount }), "Ana, €10.00");
    assert.equal(subject({ payment_id: "p3", amount }), "€10.00");
});
