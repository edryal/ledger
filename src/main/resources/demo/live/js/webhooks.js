// What the webhook deliveries say, in words.
//
// Pure functions without any browser code. Tests: tools/demo-tests/webhooks.test.mjs

import { formatMoney } from "./money.js";

/** The most the API lists at once. */
export const MOST_LISTED = 100;

/** Webhooks that failed at least once and are waiting for their next try. */
export const failing = (deliveries) =>
    deliveries.filter((delivery) => delivery.status === "PENDING" && delivery.attempts > 0);

/** Whether someone should look: webhooks fail, or were given up. */
export const needAttention = ({ waiting, deliveries }) =>
    waiting > 0 || deliveries.some((delivery) => delivery.status === "DEAD");

/** @param waiting how many webhooks wait, at most MOST_LISTED are known */
export function countText(waiting) {
    if (waiting === 1) return "1 webhook waits";
    return `${waiting >= MOST_LISTED ? `${MOST_LISTED} or more` : waiting} webhooks wait`;
}

/** @returns {kind: "delivered" | "waiting" | "failed" | "over", text} */
export function progressOf(delivery, now) {
    const { status, attempts } = delivery;
    if (status === "DELIVERED") {
        return { kind: "delivered", text: attempts === 1 ? "Delivered" : `Delivered on try ${attempts}` };
    }
    if (status === "DEAD") return { kind: "failed", text: `Given up after ${attempts} tries` };
    if (status === "CANCELLED") return { kind: "over", text: "Cancelled" };
    if (attempts === 0) return { kind: "waiting", text: "Sending" };
    const seconds = Math.ceil((Date.parse(delivery.next_attempt_at) - now) / 1000);
    const next = seconds > 0 ? `next in ${durationText(seconds)}` : "trying again";
    return { kind: "failed", text: `Failed ${attempts}x, ${next}` };
}

export function durationText(seconds) {
    if (seconds < 60) return `${seconds} s`;
    const minutes = Math.floor(seconds / 60);
    if (minutes < 60) return seconds % 60 === 0 ? `${minutes} min` : `${minutes} min ${seconds % 60} s`;
    return `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

/** Who and what it's about, e.g. "Ana: Coffee beans, €25.99". Declined payments aren't in the journal. */
export function subjectOf(book, { event }) {
    const payment = book.payments.get(event.data.payment_id);
    const customer = book.accounts.get(payment?.customerId ?? event.data.customer_account_id)?.name;
    const names = [customer, payment?.description].filter(Boolean).join(": ");
    return [names, formatMoney(event.data.amount.value)].filter(Boolean).join(", ");
}
