// Tests for the live demo's request history. Needs only Node.js 22 or newer:
//   node --test tools/demo-tests/*.test.mjs

import assert from "node:assert/strict";
import { test } from "node:test";

import {
    addRequest, barsOf, KEPT, outcomeOf, readable, readableHeaders, shortPath,
} from "../../src/main/resources/demo/live/js/requests.js";

const ID = "0b1c2d3e-aaaa-4bbb-8ccc-1234567890ab";

test("requests are added at the end, and the list given isn't changed", () => {
    const before = [{ id: 1 }];
    assert.deepEqual(addRequest(before, { id: 2 }), [{ id: 1 }, { id: 2 }]);
    assert.deepEqual(before, [{ id: 1 }]);
});

test("only the newest requests are kept", () => {
    let requests = [];
    for (let id = 1; id <= KEPT; id++) requests = addRequest(requests, { id });
    assert.equal(requests.length, KEPT);
    assert.equal(requests[0].id, 1);
    requests = addRequest(requests, { id: KEPT + 1 });
    assert.equal(requests.length, KEPT);
    assert.equal(requests[0].id, 2);
    assert.equal(requests.at(-1).id, KEPT + 1);
});

test("IDs in paths are shortened", () => {
    assert.equal(shortPath(`/v1/payments/${ID}/capture`), "/v1/payments/0b1c2d3e.../capture");
    assert.equal(shortPath(`/${ID}/${ID}`), "/0b1c2d3e.../0b1c2d3e...");
    assert.equal(shortPath("/v1/deposits"), "/v1/deposits");
});

test("the outcome is the problem, the payment's status, or the size of the burst", () => {
    assert.equal(outcomeOf({ status: 0, body: null }), "The server can't be reached");
    assert.equal(outcomeOf({ status: 201, body: { id: ID, status: "DECLINED" } }), "DECLINED");
    // Problem Details have a title and a numeric status.
    assert.equal(outcomeOf({ status: 409, body: { title: "Invalid state", status: 409 } }), "Invalid state");
    assert.equal(outcomeOf({ status: 200, body: { results: [{}, {}], elapsed_millis: 1 } }),
        "2 payments at once");
    assert.equal(outcomeOf({ status: 201, body: { entry_id: ID } }), null);
    assert.equal(outcomeOf({ status: 500, body: null }), null);
});

test("API keys are never shown in full", () => {
    // They're base64url, so - and _ can be anywhere.
    const key = "sk_test_-4_dEF-Hijkl_1234-";
    const headers = readableHeaders({ "Content-Type": "application/json", Authorization: `Bearer ${key}` });
    assert.equal(headers, "Content-Type: application/json\nAuthorization: Bearer sk_test_-4_d...");
    const body = readable({ api_key: key, count: 50 });
    assert.equal(body, '{\n  "api_key": "sk_test_-4_d...",\n  "count": 50\n}');
});

test("the bars of a burst are on one scale, in the order of the answers", () => {
    const result = (index, started_micros, finished_micros, more) =>
        ({ index, http_status: 201, payment_status: "AUTHORIZED", replayed: false, started_micros, finished_micros, ...more });
    const bars = barsOf([
        result(0, 14, 204, { payment_status: "DECLINED" }),
        result(1, 4, 54),
        result(2, 14, 54, { replayed: true }),
        result(3, 24, 104, { http_status: 500, payment_status: null }),
    ]);
    assert.deepEqual(bars, [
        { index: 1, status: 201, outcome: "AUTHORIZED", millis: 0.05, start: 0, width: 25 },
        { index: 2, status: 201, outcome: "REPEATED", millis: 0.04, start: 5, width: 20 },
        { index: 3, status: 500, outcome: "FAILED", millis: 0.08, start: 10, width: 40 },
        { index: 0, status: 201, outcome: "DECLINED", millis: 0.19, start: 5, width: 95 },
    ]);
});

test("the scale starts with the first request and ends with the last answer", () => {
    const at = (index, started_micros, finished_micros) => ({ index, http_status: 201, started_micros, finished_micros });
    const placesOf = (...results) => barsOf(results).map(({ start, width }) => [start, width]);
    // The time for preparing the requests used to leave a gap before all bars.
    assert.deepEqual(placesOf(at(0, 1, 11), at(1, 1, 21)), [[0, 50], [0, 100]]);
    assert.deepEqual(placesOf(at(0, 7, 9)), [[0, 100]]);
    assert.deepEqual(placesOf(at(0, 3, 3)), [[0, 0]]);
});
