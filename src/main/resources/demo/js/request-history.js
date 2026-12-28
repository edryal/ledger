// The tool with every request the page sent.
import { useState } from "preact/hooks";

import { html } from "./html.js";
import { barsOf, outcomeOf, readable, readableHeaders, shortPath } from "./requests.js";

export const REQUESTS_ICON = html`
    <svg viewBox="0 0 20 20" aria-hidden="true"><path d="M3 7h13M12.5 3.5 16 7l-3.5 3.5M17 13H4M7.5 9.5 4 13l3.5 3.5" stroke-linejoin="round" /></svg>`;

/** @param requests see requests.js */
export function RequestHistory({ requests }) {
    const [openId, setOpenId] = useState(null);
    return html`
        <p class="hint">Newest first. Click one to see what was sent and what came back. What the page asks by itself
            every few seconds isn't listed.</p>
        <div class="entries">
            ${requests.length === 0 && html`<p class="nothing">Nothing yet. Buy something, or try to break it.</p>`}
            ${[...requests].reverse().map((request) => html`
                <${Request} key=${request.id} request=${request} open=${request.id === openId}
                    onToggle=${() => setOpenId(request.id === openId ? null : request.id)} />`)}
        </div>`;
}

function Request({ request, open, onToggle }) {
    const { method, path, status, ok, millis, sentAt } = request;
    const outcome = outcomeOf(request);
    return html`
        <div class="call">
            <button aria-expanded=${open} title=${path} onClick=${onToggle}>
                <span class="line"><b>${method}</b> <span>${shortPath(path)}</span></span>
                <span class="line facts">
                    <b class=${ok ? "ok" : "refused"}>${status || "no answer"}</b>
                    ${outcome && html`<span>${outcome}</span>`}
                    <span class="when">${millis} ms, ${sentAt.toLocaleTimeString("en-GB")}</span>
                </span>
            </button>
            ${open && html`<${Details} request=${request} />`}
        </div>`;
}

function Details({ request }) {
    const { method, path, headers, sent, body } = request;
    const headerLines = readableHeaders(headers);
    return html`
        <div class="details">
            <h3>Sent</h3>
            <pre>${`${method} ${path}`}${headerLines && `\n${headerLines}`}${sent !== undefined && `\n\n${readable(sent)}`}</pre>
            <h3>Answer</h3>
            ${body?.results ? html`<${Burst} results=${body.results} />` : html`<pre>${body ? readable(body) : "Nothing came back."}</pre>`}
        </div>`;
}

/** The answer to a burst has one result per payment request. As bars it shows that they waited for each other. */
function Burst({ results }) {
    const repeated = results.some((result) => result.replayed);
    return html`
        <p>The server sent itself ${results.length} x <code>POST /v1/payments</code> at the same moment. The longer a bar,
            the longer that request waited for its turn. They're in the order the answers arrived.</p>
        ${repeated && html`<p>One request did the work. The others waited for it and got its stored answer, so some of
            them can be back before it.</p>`}
        <ol class="burst">
            ${barsOf(results).map((bar) => html`
                <li key=${bar.index} class=${bar.outcome.toLowerCase()}>
                    <span class="track"><i style=${{ marginLeft: `${bar.start}%`, width: `${bar.width}%` }}></i></span>
                    <span>${bar.status} ${bar.outcome}</span>
                    <span class="money">${bar.millis.toFixed(1)} ms</span>
                </li>`)}
        </ol>`;
}
