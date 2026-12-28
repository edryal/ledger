// The tool with the webhooks the ledger sends to the shop.
import { useState } from "preact/hooks";

import { html } from "./html.js";
import { readable } from "./requests.js";
import { countText, progressOf, subjectOf } from "./webhooks.js";

export const WEBHOOKS_ICON = html`
    <svg viewBox="0 0 20 20" aria-hidden="true"><path d="M10 2.5v2M5 13.5V9.5a5 5 0 0 1 10 0v4l1.5 1.5h-13zM8.5 17.5h3" stroke-linejoin="round" /></svg>`;

/** @param webhooks see use-webhooks.js */
export function WebhookList({ book, webhooks }) {
    const [openId, setOpenId] = useState(null);
    const { online, received, deliveries, waiting, setOnline, retryNow, sendAgain } = webhooks;
    const now = Date.now();
    return html`
        <p class="hint">The ledger tells the shop about every payment with a signed request. Take the shop offline and
            see what happens to them.</p>
        <div class="shop-state ${online ? "" : "offline"}">
            <button role="switch" aria-checked=${online} onClick=${() => setOnline(!online)}>
                <i></i> The shop is ${online ? "online" : "offline"}
            </button>
            ${!online && html`<p>Payments still work, but the shop doesn't hear about them. The ledger keeps the
                webhooks and tries again later.</p>`}
            ${waiting > 0 && html`
                <p><b>${countText(waiting)}.</b> After each failure the ledger waits twice as long: 30 seconds, 1 minute,
                    2 minutes and so on. After 10 tries it gives up.</p>
                <button class="now" onClick=${retryNow}>Retry now</button>`}
        </div>
        <div class="entries">
            ${deliveries.length === 0 && html`<p class="nothing">Nothing yet. Buy something first.</p>`}
            ${deliveries.map((delivery) => html`
                <${Webhook} key=${delivery.id} delivery=${delivery} subject=${subjectOf(book, delivery)}
                    progress=${progressOf(delivery, now)} received=${received.get(delivery.id)}
                    open=${delivery.id === openId} onToggle=${() => setOpenId(delivery.id === openId ? null : delivery.id)}
                    onSendAgain=${() => sendAgain(delivery.id)} />`)}
        </div>`;
}

function Webhook({ delivery, subject, progress, received, open, onToggle, onSendAgain }) {
    return html`
        <div class="call">
            <button aria-expanded=${open} onClick=${onToggle}>
                <span class="line"><b>${delivery.event_type}</b></span>
                <span class="line facts"><span>${subject}</span></span>
                <span class="progress ${progress.kind}">${progress.text}</span>
            </button>
            ${open && html`
                <div class="details">
                    ${delivery.last_error && html`<h3>Last answer</h3><pre>${delivery.last_error}</pre>`}
                    ${delivery.status === "DEAD" && html`<button class="now" onClick=${onSendAgain}>Send it again</button>`}
                    <h3>What the ledger sends</h3>
                    <pre>${readable(delivery.event)}</pre>
                    ${received && html`<${Check} received=${received} />`}
                </div>`}
        </div>`;
}

function Check({ received }) {
    return html`
        <h3>What the shop checked</h3>
        <pre>Ledger-Signature: ${received.signature}</pre>
        <p class="checked">Only the ledger and the shop know the secret behind this signature. The shop calculated it too
            and got the same, so the webhook is genuine.
            ${received.times > 1 && ` It arrived ${received.times} times, and the shop knows by its ID that it's the same one.`}</p>`;
}
