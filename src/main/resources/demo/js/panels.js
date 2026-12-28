// The panels that open next to a customer or a held payment.
import { useEffect, useState } from "preact/hooks";

import { html } from "./html.js";
import { formatMoney } from "./money.js";
import {
    CUSTOMER_PANEL_WIDTH, customerPanelGap, holdsRadius, PAYMENT_PANEL_WIDTH, panelsEnd, SHOP_PANEL_WIDTH, shopPanelGap,
} from "./places.js";
import { PRODUCTS } from "./products.js";

const TOP_UP_CENTS = 5000;

export function CustomerPanel({ customer, place, size, onPay, onTopUp }) {
    return html`
        <div class="panel" style=${besides(place, customerPanelGap(size), CUSTOMER_PANEL_WIDTH, size)} role="group" aria-label="What ${customer.name} can do">
            <h2>${customer.name} buys</h2>
            ${PRODUCTS.map((product) => html`
                <button key=${product.name} onClick=${() => onPay(customer, product)}>
                    <span>${product.name}</span><span class="money">${formatMoney(product.cents)}</span>
                </button>`)}
            <button class="quiet" onClick=${() => onTopUp(customer, TOP_UP_CENTS)}>
                <span>Top up the wallet</span><span class="money">${formatMoney(TOP_UP_CENTS)}</span>
            </button>
        </div>`;
}

/** @param loadPayment (id) => payment, asked from the API because the fee isn't in the journal before the capture */
export function PaymentPanel({ payment, customerName, place, size, loadPayment, onCapture, onVoid }) {
    const [details, setDetails] = useState(null);
    useEffect(() => {
        let current = true;
        setDetails(null);
        loadPayment(payment.id).then((loaded) => current && setDetails(loaded));
        return () => {
            current = false;
        };
    }, [payment.id]);

    return html`
        <div class="panel wide" style=${besides(place, holdsRadius(size) + 14, PAYMENT_PANEL_WIDTH, size)} role="group" aria-label="What the shop can do">
            <h2>${customerName}: ${payment.description}</h2>
            <p>
                <b class="money">${formatMoney(payment.amount)}</b> left the wallet and waits for the shop.
                ${details && html` If the shop captures it, it gets${" "}
                <b class="money">${formatMoney(details.net.value)}</b> and <b class="money">${formatMoney(details.fee.value)}</b> is the fee.`}
            </p>
            <button class="capture" onClick=${() => onCapture(payment)}>Capture: take the money</button>
            <button class="quiet" onClick=${() => onVoid(payment)}>Void: give it back</button>
        </div>`;
}

/**
 * What the shop sold, and how much of it it gives back.
 *
 * @param sales    see refundablePayments in book.js
 * @param nameOf   (customerId) => name
 * @param onRefund (payment, cents) => void
 * @param online   whether the shop gets webhooks
 * @param onSwitch (online) => void
 */
export function ShopPanel({ name, cents, sales, nameOf, place, size, onRefund, online, onSwitch }) {
    const [openId, setOpenId] = useState(null);
    return html`
        <div class="panel wide" style=${besides(place, -shopPanelGap(size) - SHOP_PANEL_WIDTH, SHOP_PANEL_WIDTH, size)}
            role="group" aria-label="What ${name} sold">
            <h2>${name} sold</h2>
            ${sales.length === 0 && html`<p>Nothing yet. A payment is sold when the shop captures it.</p>`}
            <div class="sales">
                ${sales.map((sale) => html`
                    <button key=${sale.id} aria-expanded=${sale.id === openId}
                        onClick=${() => setOpenId(sale.id === openId ? null : sale.id)}>
                        <span>${nameOf(sale.customerId)}: ${sale.description}
                            ${sale.refunded > 0 && html`<small>${formatMoney(sale.refunded)} refunded</small>`}</span>
                        <span class="money">${formatMoney(sale.amount)}</span>
                    </button>
                    ${sale.id === openId && html`
                        <${Refund} key=${`${sale.id}:${sale.refunded}`} sale=${sale} available=${cents}
                            onRefund=${(amount) => onRefund(sale, amount)} />`}`)}
            </div>
            <button class="quiet" onClick=${() => onSwitch(!online)}>${online ? "Take the shop offline" : "Bring the shop back online"}</button>
        </div>`;
}

function Refund({ sale, available, onRefund }) {
    const left = sale.amount - sale.refunded;
    const [amount, setAmount] = useState(left);
    const [sent, setSent] = useState(false);
    const send = async () => {
        setSent(true);
        await onRefund(amount);
        setSent(false);
    };
    return html`
        <div class="refund">
            <input type="range" min="1" max=${left} value=${amount} aria-label="How much to refund"
                aria-valuetext=${formatMoney(amount)} onInput=${(event) => setAmount(event.target.valueAsNumber)} />
            <button class="give" disabled=${sent} onClick=${send}>
                <span>${amount === sale.amount ? "Refund everything" : amount === left ? "Refund the rest" : "Refund a part"}</span>
                <span class="money">${formatMoney(amount)}</span>
            </button>
            <p>${available < amount
                ? `The shop only has ${formatMoney(available)}. Refund less, or sell something else first.`
                : "The shop pays this from its earnings."}
                ${" "}It doesn't get the fee of ${formatMoney(sale.fee)} back.</p>
        </div>`;
}

// Moved up by as much as the place is down, so a panel near the bottom of the map opens upwards. Then moved further up
// if it would end too low. In translateY, 100% is the panel's own height, which only the browser knows.
function besides({ x, y }, gap, width, size) {
    const top = y * size.height;
    const highest = `${8 - top}px`;
    const lowest = `calc(${panelsEnd(size) - top}px - 100%)`;
    return {
        left: `${Math.max(8, Math.min(x * size.width + gap, size.width - width - 8))}px`,
        top: `${y * 100}%`,
        transform: `translateY(max(${highest}, min(${-y * 100}%, ${lowest})))`,
    };
}
