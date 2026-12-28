// The attempts to break the ledger: what each one needs, and what its answers mean. The conclusions come only from what
// the server answered. If the ledger ever got it wrong, "ok" would be false and the page would say so.
//
// Pure functions without any browser code. Tests: tools/demo-tests/experiments.test.mjs

import { heldPayments } from "./book.js";
import { formatMoney } from "./money.js";
import { PRODUCTS } from "./products.js";

/** How many requests a burst sends at the same moment. */
export const BURST = 50;
/** About as many should fit into the wallet, so there's something to see on both sides. */
const FITTING = 7;
/** What the shop gives itself in the database: 1000 euros. */
export const FORGED_CENTS = 100_000;

/** The customer with the most money. */
export function richestCustomer(book) {
    return [...book.accounts.values()]
        .filter((account) => account.kind === "customer")
        .map((account) => ({ id: account.id, name: account.name, cents: book.balances.get(account.id) }))
        .reduce((richest, customer) => (customer.cents > richest.cents ? customer : richest));
}

/** @returns {customer, product} so that some of the purchases fit and some don't, or null if nobody has enough money */
export function doubleSpendPlan(book) {
    const customer = richestCustomer(book);
    const distance = (product) => Math.abs(Math.floor(customer.cents / product.cents) - FITTING);
    const possible = PRODUCTS.filter((product) => {
        const fitting = Math.floor(customer.cents / product.cents);
        return fitting >= 1 && fitting < BURST;
    });
    if (possible.length === 0) return null;
    return { customer, product: possible.reduce((best, product) => (distance(product) < distance(best) ? product : best)) };
}

/** @returns {customer, product} for one purchase, or null if nobody can pay it */
export function purchasePlan(book, product = PRODUCTS[0]) {
    const customer = richestCustomer(book);
    return customer.cents >= product.cents ? { customer, product } : null;
}

/** @param results from the burst endpoint, one per request */
export function doubleSpendResult({ customer, product }, results) {
    const paid = results.filter((result) => result.payment_status === "AUTHORIZED").length;
    const declined = results.filter((result) => result.payment_status === "DECLINED").length;
    const spent = paid * product.cents;
    const cells = results.map((result) =>
        ({ AUTHORIZED: "paid", DECLINED: "declined" })[result.payment_status] ?? "failed");
    return {
        ok: paid + declined === results.length && spent <= customer.cents,
        cells: cells.sort((a, b) => ORDER.indexOf(a) - ORDER.indexOf(b)),
        text: `${paid} went through and ${declined} were declined. Together they cost ${formatMoney(spent)}, `
            + `and ${customer.name} had ${formatMoney(customer.cents)}.`,
    };
}

/** @param results from the burst endpoint, all sent with the same idempotency key */
export function retryResult({ customer, product }, results) {
    const payments = new Set(results.map((result) => result.payment_id));
    const created = results.filter((result) => result.http_status === 201 && !result.replayed).length;
    const repeated = results.filter((result) => result.http_status === 201 && result.replayed).length;
    const declined = results.some((result) => result.payment_status === "DECLINED");
    const first = declined ? "declined" : "paid";
    const cells = results.map((result) => (result.http_status !== 201 ? "failed" : result.replayed ? "repeated" : first));
    return {
        ok: payments.size === 1 && created === 1 && created + repeated === results.length,
        cells: cells.sort((a, b) => ORDER.indexOf(a) - ORDER.indexOf(b)),
        text: `${created} payment was ${declined ? "declined" : "made"}, and ${repeated} requests got the same answer again. `
            + `${customer.name} paid ${declined ? "nothing" : `${formatMoney(created * product.cents)} once`}.`,
    };
}

const ORDER = ["paid", "repeated", "declined", "failed"];

/** @param capture, giveBack the HTTP answers to the two requests */
export function raceResult(capture, giveBack) {
    const statuses = [capture.status, giveBack.status].sort();
    const ok = statuses[0] === 200 && statuses[1] === 409;
    if (!ok) return { ok, text: `The capture answered ${capture.status} and the void ${giveBack.status}.` };
    return {
        ok,
        text: capture.ok
            ? "The capture was first, so the shop has the money. The void was refused with 409."
            : "The void was first, so the customer has the money back. The capture was refused with 409.",
    };
}

/** How much of a payment each of two refunds gives back. Together it's more than was paid. */
export const refundPart = (cents) => Math.ceil(0.6 * cents);

/** @param answers the HTTP answers to the two refunds */
export function doubleRefundResult({ customer, product }, answers) {
    const paidBack = answers.filter((answer) => answer.status === 201).length * refundPart(product.cents);
    const refused = answers.filter((answer) => [409, 422].includes(answer.status));
    const ok = refused.length === 1 && paidBack === refundPart(product.cents);
    if (!ok) return { ok, text: `The refunds answered ${answers.map((answer) => answer.status).join(" and ")}.` };
    return {
        ok,
        text: `One refund went through, the other was refused with ${refused[0].status}. `
            + `${customer.name} paid ${formatMoney(product.cents)} and got ${formatMoney(paidBack)} back.`,
    };
}

/** @param answer the HTTP answer to the attempt to change an entry */
export function rewriteResult(answer) {
    const ok = answer.status === 409 && answer.body?.type === "/problems/append-only";
    return { ok, text: ok ? "PostgreSQL refused:" : `The server answered ${answer.status}.`, quote: answer.body?.detail };
}

/** @param answer the shop's HTTP answer to a webhook that isn't from the ledger */
export function fakeWebhookResult(answer) {
    const ok = answer.status === 401;
    return {
        ok,
        verdict: ok ? "Refused" : "The shop believed it",
        text: `The shop answered ${answer.status}${ok ? ":" : "."}`,
        quote: answer.body?.detail,
    };
}

/** @param ids the payments whose 7 days are over. Changes with the book, until all of them have expired. */
export function expiryResult(book, ids) {
    const waiting = heldPayments(book).filter((payment) => ids.includes(payment.id)).length;
    const expired = ids.map((id) => book.payments.get(id)).filter((payment) => payment?.status === "EXPIRED");
    const cents = expired.reduce((sum, payment) => sum + payment.amount, 0);
    const payments = (count) => (count === 1 ? "1 payment" : `${count} payments`);
    if (waiting > 0) return { ok: true, waiting: true, text: `Waiting for ${payments(waiting)} to expire...` };
    return { ok: true, text: `${payments(expired.length)} expired, and ${formatMoney(cents)} went back to the customers.` };
}

const WRONG_BALANCE = /^account (\S+) has stored balance (-?\d+) but postings sum to (-?\d+)$/;

/**
 * What the server's integrity checks found.
 *
 * @param health the body of /actuator/health
 * @returns {wrongBalances: Map of account ID to {stored, real}, others: [text]}
 */
export function problemsOf(health) {
    const problems = ["ledger", "payments"].flatMap((name) => health?.components?.[name]?.details?.problems ?? []);
    const wrongBalances = new Map();
    const others = [];
    for (const problem of problems) {
        const [, id, stored, real] = problem.match(WRONG_BALANCE) ?? [];
        if (id) wrongBalances.set(id, { stored: Number(stored), real: Number(real) });
        else others.push(problem);
    }
    return { wrongBalances, others };
}

export const NO_PROBLEMS = { wrongBalances: new Map(), others: [] };
export const countOf = ({ wrongBalances, others }) => wrongBalances.size + others.length;
