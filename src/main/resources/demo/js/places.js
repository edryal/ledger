// Where everything is on the map. Works for wide and narrow windows: labels, panels and circles keep the room they
// need, and only the space between them shrinks. No browser code. Tests: tools/demo-tests/places.test.mjs

import { OTHERS, OUTSIDE } from "./book.js";

// Lengths in pixels.
/** Room for a customer's name and balance. */
const CUSTOMER_LABEL = 96;
/** From the center of a customer's circle to its label, at the usual size. Also in style.css. */
const LABEL_GAP = 60;
/** The widths are also in style.css. */
export const CUSTOMER_PANEL_WIDTH = 196;
export const PAYMENT_PANEL_WIDTH = 264;
export const SHOP_PANEL_WIDTH = 264;
/** The radius of an account with about 1500 euros, at the usual size. More is rare. */
const LARGE_ACCOUNT = 48;
const OUTSIDE_BOX = { width: 180, height: 48 };
const SPACING = 14;
/** Name, amount and hint of an account. */
const LABEL_HEIGHT = 66;

// The heights of the places, from 0 to 1.
const FIRST_CUSTOMER_Y = 0.12;
const LAST_CUSTOMER_Y = 0.88;
const CUSTOMERS = 5;
const Y = { holds: 0.4, bank: 0.86, shop: 0.27, fees: 0.62, [OTHERS]: 1.05 };
const OUTSIDE_Y = 0.93;

const LARGEST_BALLS = 2.5;
const BALLS_STEP = 0.05;

// "size" is the same in all functions: {width, height, balls}, the map's size, and how large the balls are.
// 1 is the usual size, and it can be up to largestBalls(size).

/** The radius of the ring around the payments on hold. */
export function holdsRadius({ width, balls }) {
    return Math.round(balls * Math.min(118, Math.max(84, width * 0.108)));
}

/** From the center of a customer's circle to its panel. */
export const customerPanelGap = ({ balls }) => 58 * balls;

/** From the center of the shop's circle to its panel on the left. The label below the circle is about 150 wide. */
export const shopPanelGap = ({ balls }) => Math.max(84, LARGE_ACCOUNT * balls + SPACING);

function columnsOf(size) {
    const { width, balls } = size;
    const customers = Math.max(CUSTOMER_LABEL + LABEL_GAP * balls, 0.15 * width);
    const panelEnd = customers + customerPanelGap(size) + CUSTOMER_PANEL_WIDTH;
    // A customer's panel must not cover the hold circle, because that's where the money arrives.
    const holds = Math.max(0.52 * width, panelEnd + SPACING + holdsRadius(size));
    const earners = Math.min(0.85 * width, width - Math.max(90, LARGE_ACCOUNT * balls + SPACING));
    return { customers, holds, earners, outside: (customers + holds) / 2 };
}

/**
 * @param accounts [{id, kind}]
 * @returns Map of account ID to {x, y, kind}, x and y are the center, from 0 to 1. OUTSIDE has a place too.
 */
export function placesOf(accounts, size) {
    const columns = columnsOf(size);
    const x = {
        customer: columns.customers,
        holds: columns.holds,
        bank: columns.holds,
        shop: columns.earners,
        fees: columns.earners,
        [OTHERS]: columns.customers,
    };
    const customers = accounts.filter((account) => account.kind === "customer");
    const customerY = (account) => FIRST_CUSTOMER_Y
        + (LAST_CUSTOMER_Y - FIRST_CUSTOMER_Y) * customers.indexOf(account) / Math.max(1, customers.length - 1);

    const places = new Map(accounts.map((account) => [account.id, {
        x: x[account.kind] / size.width,
        y: account.kind === "customer" ? customerY(account) : Y[account.kind],
        kind: account.kind,
    }]));
    places.set(OUTSIDE, { x: columns.outside / size.width, y: OUTSIDE_Y, kind: OUTSIDE });
    return places;
}

/** @returns how large the balls can be on this map before they touch each other or a label, at least 1 */
export function largestBalls({ width, height }) {
    let steps = Math.round((LARGEST_BALLS - 1) / BALLS_STEP);
    while (steps > 0 && !hasRoom({ width, height, balls: 1 + steps * BALLS_STEP })) steps--;
    return Number((1 + steps * BALLS_STEP).toFixed(2));
}

function hasRoom(size) {
    const { width, height, balls } = size;
    const { customers, holds, earners, outside } = columnsOf(size);
    const ball = LARGE_ACCOUNT * balls;
    const ring = holdsRadius(size);
    const customersApart = (LAST_CUSTOMER_Y - FIRST_CUSTOMER_Y) / (CUSTOMERS - 1) * height;
    return customersApart >= 2 * ball
        && FIRST_CUSTOMER_Y * height >= ball
        && (1 - Y.bank) * height >= ball
        && earners - holds >= ring + SPACING + ball
        && width - earners >= ball
        && outside - customers >= ball + OUTSIDE_BOX.width / 2
        && Y.holds * height >= ring + LABEL_HEIGHT
        // The buttons are between the ring and the bank.
        && (Y.bank - Y.holds) * height >= ring + 46 + ball
        && (Y.fees - Y.shop) * height >= 2 * ball + LABEL_HEIGHT;
}

/** Panels end here, so they never cover the box for the outside. In pixels from the top of the map. */
export function panelsEnd({ height }) {
    return OUTSIDE_Y * height - OUTSIDE_BOX.height / 2 - SPACING;
}

/**
 * The diameter of an account's circle. The same for all accounts, so more money is always a larger circle. It grows
 * slower and slower and never reaches 134 times the size of the balls, so a rich account doesn't cover the others.
 */
export function circleSize(cents, balls) {
    const root = Math.sqrt(Math.max(0, cents) / 100);
    return balls * (34 + 100 * root / (root + 25));
}

const GOLDEN_ANGLE = Math.PI * (3 - Math.sqrt(5));
/** How many payments fit at each spacing. Fixed steps, so the others only move when a step is full. */
const CAPACITIES = [7, 19, 48, 110, 250, 600];

/** @returns the distance between payments on hold, so that this many slots fit into the ring */
export function slotSpacing(slotCount, radius) {
    const capacity = CAPACITIES.find((candidate) => candidate >= slotCount) ?? slotCount;
    return (radius - 12) / (Math.sqrt(capacity) + 0.8);
}

/** The largest circle that doesn't touch its neighbors. The closest two slots are 1.546 times the spacing apart. */
export const largestHeld = (spacing) => 1.54 * spacing;

/** The way sunflowers place their seeds: even spacing for any number of them. */
export function slotPosition(slot, spacing) {
    const distance = spacing * Math.sqrt(slot + 0.5);
    return { x: distance * Math.cos(slot * GOLDEN_ANGLE), y: distance * Math.sin(slot * GOLDEN_ANGLE) };
}
