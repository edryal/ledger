import { useEffect, useLayoutEffect, useMemo, useRef } from "preact/hooks";

import { heldPayments, OUTSIDE } from "./book.js";
import { html } from "./html.js";
import { formatAmount, formatMoney } from "./money.js";
import { circleSize, holdsRadius, largestHeld, slotPosition, slotSpacing } from "./places.js";
import { RollingMoney } from "./rolling-money.js";
import { countText } from "./webhooks.js";

function routesOf(accounts) {
    const idOf = (kind) => accounts.find((account) => account.kind === kind).id;
    const customers = accounts.filter((account) => account.kind === "customer");
    return [
        ...customers.map((customer) => [customer.id, idOf("holds")]),
        ...customers.map((customer) => [OUTSIDE, customer.id]),
        [OUTSIDE, idOf("bank")],
        [idOf("holds"), idOf("shop")],
        [idOf("holds"), idOf("fees")],
    ];
}

/**
 * @param places   where each account is, see places.js
 * @param theme    the coins are drawn in its colors
 * @param size     {width, height, balls}, see places.js
 * @param onSize   ({width, height}) => void, called when the map changes its size
 * @param selected {type: "customer" | "shop" | "payment", id} or null
 * @param wrongBalances Map of account ID to {stored, real}, balances that don't match the journal
 * @param webhooks {online, waiting}, whether the shop can be reached, and how many webhooks wait for it
 * @param notice   {accountId, text, id}, shown at an account, or null
 */
export function MoneyMap(
    { book, places, size, theme, coins, onSize, selected, onSelect, notice, busy, onCaptureAll, onVoidAll, wrongBalances,
        webhooks, children }) {
    const map = useRef(null);
    const routesCanvas = useRef(null);
    const coinsCanvas = useRef(null);
    // The accounts never change, so this is computed once.
    const accounts = useMemo(() => [...book.accounts.values()], [book.accounts]);
    useEffect(
        () => coins.attach(routesCanvas.current, coinsCanvas.current, places, routesOf(accounts)),
        [places, theme]);
    // Measured before the browser draws, so nothing jumps.
    useLayoutEffect(() => {
        const measure = () => onSize({ width: map.current.clientWidth, height: map.current.clientHeight });
        measure();
        const observer = new ResizeObserver(measure);
        observer.observe(map.current);
        return () => observer.disconnect();
    }, []);

    const visible = accounts.filter((account) => ["customer", "shop", "fees", "bank"].includes(account.kind));
    return html`
        <section class="map" ref=${map} style=${{ "--balls": size.balls }} aria-label="Accounts and the money moving between them">
            <canvas ref=${routesCanvas}></canvas>
            <canvas class="coins" ref=${coinsCanvas}></canvas>
            <${Holds} place=${placeOfKind(places, "holds")} radius=${holdsRadius(size)} balls=${size.balls}
                payments=${heldPayments(book)} total=${balanceOfKind(book, "holds")}
                selected=${selected} onSelect=${onSelect}
                busy=${busy} onCaptureAll=${onCaptureAll} onVoidAll=${onVoidAll} />
            <${Outside} place=${places.get(OUTSIDE)} />
            ${visible.map((account) => html`
                <${Account} balls=${size.balls} key=${account.id} account=${account} place=${places.get(account.id)}
                    cents=${book.balances.get(account.id)}
                    selected=${selected?.id === account.id} onSelect=${onSelect}
                    wrong=${wrongBalances.get(account.id)} offline=${account.kind === "shop" && !webhooks.online}
                    hint=${account.kind === "shop" ? shopHint(webhooks) : HINTS[account.kind]}
                    notice=${notice?.accountId === account.id ? notice : null} />`)}
            ${children}
        </section>`;
}

function balanceOfKind(book, kind) {
    const account = [...book.accounts.values()].find((candidate) => candidate.kind === kind);
    return book.balances.get(account.id);
}

const placeOfKind = (places, kind) => [...places.values()].find((place) => place.kind === kind);

const HINTS = {
    fees: "the platform's share",
    bank: "the real money",
};

function shopHint({ online, waiting }) {
    if (waiting > 0) return `${online ? "" : "offline, "}${countText(waiting)}`;
    return online ? "the shop's earnings" : "offline";
}

function Account({ account, place, balls, cents, selected, onSelect, wrong, offline, hint, notice }) {
    const size = circleSize(cents, balls);
    const position = { left: `${place.x * 100}%`, top: `${place.y * 100}%`, "--size": `${size}px` };
    const content = html`
        <span class="circle" style=${{ width: `${size}px`, height: `${size}px` }}></span>
        <span class="label">
            <span class="name">${account.name}</span>
            <${RollingMoney} cents=${cents} />
            ${wrong
                ? html`<span class="hint forged">database: ${formatMoney(wrong.stored)}</span>`
                : hint && html`<span class="hint">${hint}</span>`}
        </span>
        ${notice && html`<span class="notice ${place.y > 0.8 || account.kind === "shop" ? "above" : ""}" key=${notice.id} role="status">${notice.text}</span>`}`;

    if (!["customer", "shop"].includes(account.kind)) {
        return html`<div class="account ${account.kind} ${wrong ? "wrong" : ""}" style=${position}>${content}</div>`;
    }
    const select = () => onSelect(selected ? null : { type: account.kind, id: account.id });
    return html`
        <button class="account ${account.kind} ${selected ? "selected" : ""} ${wrong ? "wrong" : ""} ${offline ? "offline" : ""}"
            style=${position} aria-expanded=${selected} onClick=${select}>${content}</button>`;
}

function Outside({ place }) {
    return html`
        <div class="outside" style=${{ left: `${place.x * 100}%`, top: `${place.y * 100}%` }}>
            <span class="name">Outside</span>
            <span class="hint">cards, bank transfers</span>
        </div>`;
}

function Holds({ place, radius, balls, payments, total, selected, onSelect, busy, onCaptureAll, onVoidAll }) {
    const position = { left: `${place.x * 100}%`, top: `${place.y * 100}%`, "--radius": `${radius}px` };
    const slotCount = 1 + Math.max(-1, ...payments.map((payment) => payment.slot));
    const spacing = slotSpacing(slotCount, radius);
    return html`
        <div class="hold-area" style=${position}>
            <div class="ring"></div>
            ${payments.length === 0 && html`<p class="empty">Paid, but not captured yet, waits here.</p>`}
            ${payments.map((payment) => html`
                <${HeldPayment} key=${payment.id} payment=${payment} spacing=${spacing} balls=${balls}
                    selected=${selected?.id === payment.id} onSelect=${onSelect} />`)}
            <div class="label">
                <span class="name">On hold</span>
                <${RollingMoney} cents=${total} />
                <span class="hint">${payments.length === 1 ? "1 payment" : `${payments.length} payments`}</span>
            </div>
            ${payments.length > 1 && html`
                <div class="all">
                    <button class="capture" disabled=${busy} onClick=${onCaptureAll}>Capture all</button>
                    <button disabled=${busy} onClick=${onVoidAll}>Void all</button>
                </div>`}
        </div>`;
}

function HeldPayment({ payment, spacing, balls, selected, onSelect }) {
    const { x, y } = slotPosition(payment.slot, spacing);
    const size = Math.min(largestHeld(spacing), balls * (34 + 1.6 * Math.sqrt(payment.amount / 100)));
    const amount = formatAmount(payment.amount);
    // The exact amount or none, never a rounded one. A character is about 0.61 times as wide as the font is high.
    const fontSize = Math.min(11 * balls, (size - 5) / (amount.length * 0.61));
    const fits = fontSize >= 10;
    const style = { left: `${x}px`, top: `${y}px`, width: `${size}px`, height: `${size}px`, fontSize: `${fontSize}px` };
    const text = `${payment.description}, ${formatMoney(payment.amount)}`;
    return html`
        <button class="held ${selected ? "selected" : ""}" style=${style} title=${text} aria-label=${text}
            aria-expanded=${selected} onClick=${() => onSelect(selected ? null : { type: "payment", id: payment.id })}>
            ${fits && amount}
        </button>`;
}
