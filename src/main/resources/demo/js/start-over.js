import { useLayoutEffect, useRef, useState } from "preact/hooks";

import { html } from "./html.js";

/** @param onStartOver () => Promise of true if it worked. The page then loads again. */
export function StartOver({ onStartOver }) {
    const [asking, setAsking] = useState(false);
    return html`
        <button class="quiet" onClick=${() => setAsking(true)}>Start over</button>
        ${asking && html`<${Question} onStartOver=${onStartOver} onClose=${() => setAsking(false)} />`}`;
}

/**
 * The browser's own dialog element. As a modal it already does what's hard to get right: it's in front of everything,
 * keeps the keyboard focus inside, and closes with Escape.
 */
function Question({ onStartOver, onClose }) {
    const dialog = useRef(null);
    const [state, setState] = useState("asking");
    // Before the browser draws, so a fast second click can't reach the page behind it.
    useLayoutEffect(() => dialog.current.showModal(), []);

    const confirm = async () => {
        setState("working");
        if (!(await onStartOver())) setState("failed");
    };
    return html`
        <dialog ref=${dialog} aria-labelledby="start-over" onClose=${onClose}
            onClick=${(event) => event.target === dialog.current && dialog.current.close()}>
            <div class="question">
                <h2 id="start-over">Start over?</h2>
                <p>You get new customers and an empty shop. What you did so far leaves this page, but it stays in the
                    database. A ledger never deletes anything.</p>
                ${state === "failed" && html`<p class="failed" role="alert">That didn't work. Is the app still running?</p>`}
                <div class="answers">
                    <button autofocus onClick=${() => dialog.current.close()}>Keep playing</button>
                    <button class="yes" disabled=${state === "working"} onClick=${confirm}>Start over</button>
                </div>
            </div>
        </dialog>`;
}
