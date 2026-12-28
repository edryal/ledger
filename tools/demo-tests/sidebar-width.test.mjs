// Tests for the width of the live demo's sidebar. Needs only Node.js 22 or newer:
//   node --test tools/demo-tests/*.test.mjs

import assert from "node:assert/strict";
import { test } from "node:test";

import {
    LARGEST, largestWidth, NARROW_PAGE, possibleWidth, SMALLEST, SMALLEST_MAP, STRIP, USUAL,
} from "../../src/main/resources/demo/live/js/sidebar-width.js";

test("a width between the limits is taken as it is", () => {
    assert.equal(possibleWidth(400, 2000), 400);
    assert.equal(possibleWidth(400.4, 2000), 400);
});

test("the sidebar never gets smaller or larger than its limits", () => {
    assert.equal(possibleWidth(1, 2000), SMALLEST);
    // The pointer can be dragged past the edge of the window.
    assert.equal(possibleWidth(-560, 2000), SMALLEST);
    assert.equal(possibleWidth(SMALLEST, 2000), SMALLEST);
    assert.equal(possibleWidth(LARGEST, 2000), LARGEST);
    assert.equal(possibleWidth(5000, 2000), LARGEST);
});

test("the map always keeps enough room", () => {
    for (let page = NARROW_PAGE; page <= 2000; page += 13) {
        const map = page - STRIP - possibleWidth(LARGEST, page);
        assert.ok(map >= SMALLEST_MAP, `the map is ${map} px wide on a page of ${page} px`);
    }
});

test("the smallest page has room for exactly the smallest sidebar", () => {
    assert.equal(largestWidth(NARROW_PAGE), SMALLEST);
    assert.equal(largestWidth(NARROW_PAGE + 10), SMALLEST + 10);
    assert.equal(largestWidth(100), SMALLEST);
});

test("without a usable width it's the usual one", () => {
    for (const nothing of [NaN, undefined, null, Infinity]) assert.equal(possibleWidth(nothing, 2000), USUAL);
});
