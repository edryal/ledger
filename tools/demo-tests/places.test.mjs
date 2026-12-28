// Tests for the live demo's map layout. Needs only Node.js 22 or newer:
//   node --test tools/demo-tests/*.test.mjs

import assert from "node:assert/strict";
import { test } from "node:test";

import { OUTSIDE } from "../../src/main/resources/demo/live/js/book.js";
import {
    circleSize, CUSTOMER_PANEL_WIDTH, customerPanelGap, holdsRadius, largestBalls, largestHeld, panelsEnd, placesOf, slotPosition,
    slotSpacing,
} from "../../src/main/resources/demo/live/js/places.js";

const ACCOUNTS = [
    ...["ana", "bogdan", "carol", "dan", "elena"].map((id) => ({ id, kind: "customer" })),
    ...["shop", "bank", "holds", "fees", "others"].map((id) => ({ id, kind: id })),
];

const MAPS = [[760, 560], [820, 600], [940, 600], [1100, 720], [1500, 900], [2130, 1150], [3400, 1300]];
const cases = MAPS.flatMap(([width, height]) => {
    const largest = largestBalls({ width, height });
    return [1, (1 + largest) / 2, largest].map((balls) => ({ width, height, balls }));
});

for (const size of cases) {
    const { width, height, balls } = size;
    const at = `at ${width}x${height} with balls of ${Math.round(balls * 100)}%`;
    const places = placesOf(ACCOUNTS, size);
    const x = (id) => places.get(id).x * width;
    const y = (id) => places.get(id).y * height;
    const radius = (euros) => circleSize(euros * 100, balls) / 2;
    const ringStart = x("holds") - holdsRadius(size);
    const ringEnd = x("holds") + holdsRadius(size);

    test(`${at} the customers' names and balances fit on the left`, () => {
        // "€1,234.56" in a wide font is about 85 px, and the label ends 60 px left of the center, times the balls.
        assert.ok(x("ana") - 60 * balls >= 85, `only ${x("ana") - 60 * balls} px`);
        assert.ok(60 * balls > radius(5000), "the circle covers the label");
    });

    test(`${at} a customer's panel doesn't cover the hold circle`, () => {
        const panelEnd = x("ana") + customerPanelGap(size) + CUSTOMER_PANEL_WIDTH;
        assert.ok(panelEnd < ringStart, `panel ends at ${panelEnd}, circle starts at ${ringStart}`);
    });

    test(`${at} the shop and the fees are right of the hold circle and inside the map`, () => {
        for (const id of ["shop", "fees"]) {
            assert.ok(x(id) - radius(1000) > ringEnd, `${id} at ${x(id)}, circle ends at ${ringEnd}`);
            assert.ok(x(id) + Math.max(75, radius(1000)) <= width, `${id} at ${x(id)}`);
        }
    });

    test(`${at} the circles don't touch each other or the edges`, () => {
        const ids = ["ana", "bogdan", "carol", "dan", "elena", "shop", "bank", "fees"];
        for (const [index, id] of ids.entries()) {
            assert.ok(y(id) - radius(1000) >= 0 && y(id) + radius(1000) <= height, `${id} leaves the map`);
            for (const other of [...ids.slice(index + 1), "holds"]) {
                const distance = Math.hypot(x(id) - x(other), y(id) - y(other));
                const otherRadius = other === "holds" ? holdsRadius(size) : radius(1000);
                assert.ok(distance >= radius(1000) + otherRadius, `${id} touches ${other}`);
            }
        }
    });

    test(`${at} a panel ends above the box for the outside`, () => {
        // The box is about 46 px high.
        assert.ok(panelsEnd(size) <= y(OUTSIDE) - 23 - 10);
    });
}

test("a larger map has room for larger balls, within limits", () => {
    const largest = MAPS.map(([width, height]) => largestBalls({ width, height }));
    largest.slice(1).forEach((balls, index) => assert.ok(balls >= largest[index], String(largest)));
    assert.ok(largestBalls({ width: 2130, height: 1150 }) >= 2, String(largest));
    assert.equal(largestBalls({ width: 300, height: 200 }), 1);
    assert.equal(largestBalls({ width: 9000, height: 9000 }), 2.5);
});

test("more money is always a larger circle, also for very large amounts", () => {
    const sizes = [0, 1, 100, 1500, 12_000, 60_906, 96_000, 1_000_000, 100_000_000].map((cents) => circleSize(cents, 1));
    sizes.slice(1).forEach((size, index) => assert.ok(size > sizes[index], `${size} after ${sizes[index]}`));
    assert.equal(sizes[0], 34);
    assert.ok(sizes.at(-1) < 134);
});

test("an account below zero has the smallest circle", () => {
    assert.equal(circleSize(-500, 1), 34);
});

test("payments on hold stay inside the ring and don't overlap, however many there are", () => {
    for (const radius of [84, 118]) {
        for (const count of [1, 2, 7, 8, 19, 42, 48, 110, 250, 700]) {
            const spacing = slotSpacing(count, radius);
            const size = largestHeld(spacing);
            const slots = Array.from({ length: count }, (_, slot) => slotPosition(slot, spacing));
            slots.forEach((slot, index) => {
                assert.ok(Math.hypot(slot.x, slot.y) + size / 2 <= radius, `slot ${index} of ${count} leaves the ring`);
                for (const other of slots.slice(index + 1)) {
                    const distance = Math.hypot(slot.x - other.x, slot.y - other.y);
                    assert.ok(distance >= size, `two of ${count} overlap: ${distance} < ${size}`);
                }
            });
        }
    }
});

test("one payment more or less doesn't move the others, within a step", () => {
    assert.equal(slotSpacing(20, 118), slotSpacing(48, 118));
    assert.equal(slotSpacing(1, 118), slotSpacing(7, 118));
    assert.ok(slotSpacing(8, 118) < slotSpacing(7, 118));
});

test("customers are spread from top to bottom in order", () => {
    const places = placesOf(ACCOUNTS, { width: 1000, height: 700, balls: 1 });
    const y = ["ana", "bogdan", "carol", "dan", "elena"].map((id) => Math.round(places.get(id).y * 100));
    assert.deepEqual(y, [12, 31, 50, 69, 88]);
});

test("a single customer has a place too", () => {
    assert.equal(placesOf([{ id: "ana", kind: "customer" }], { width: 1000, height: 700, balls: 1 }).get("ana").y, 0.12);
});
