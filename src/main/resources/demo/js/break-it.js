// The tool with the attempts to break the ledger.
import { useEffect, useLayoutEffect, useRef } from "preact/hooks";

import { heldPayments } from "./book.js";
import { BURST, doubleSpendPlan, expiryResult, FORGED_CENTS, purchasePlan } from "./experiments.js";
import { html } from "./html.js";
import { formatMoney } from "./money.js";
import { PRODUCTS } from "./products.js";

export const BREAK_IT_ICON = html`
    <svg viewBox="0 0 20 20" aria-hidden="true"><path d="M11.5 2 4.5 11.5h5L8.5 18l7-9.5h-5z" stroke-linejoin="round" /></svg>`;

const NOBODY_CAN_PAY = "Nobody has enough money. Top up a customer first.";

/** @param experiments see use-experiments.js */
export function BreakIt({ book, experiments }) {
    const { run, repair, running, results, problems } = experiments;
    const { list, end, fit } = useSteadyEnd();
    const doubleSpend = doubleSpendPlan(book);
    const retry = purchasePlan(book);
    const race = purchasePlan(book, PRODUCTS[2]);
    const held = heldPayments(book);
    // Not only the one changed here. Someone may have used a database tool.
    const wrongBalances = [...problems.wrongBalances].map(([id, balance]) => ({ id, ...balance }));
    const card = (name) => ({ onRun: () => run(name), running: running === name, blocked: running !== null, result: results[name] });

    return html`
        <p class="hint">Real requests against the real ledger. Try to make money appear or disappear.</p>
        <div class="experiments" ref=${list} onScroll=${fit}>
            <${Card} ...${card("doubleSpend")} title="Spend the same money twice" button="Buy ${BURST} times at once"
                unavailable=${!doubleSpend && "Nobody has the right amount of money. Top up a customer first."}
                why="Each payment locks the wallet, so they wait in line. Every payment sees what the one before it left.">
                ${doubleSpend && html`${doubleSpend.customer.name} has <b>${formatMoney(doubleSpend.customer.cents)}</b> and buys
                    ${" "}${BURST} x ${doubleSpend.product.name} for <b>${formatMoney(doubleSpend.product.cents)}</b> at the same moment.`}
            </${Card}>
            <${Card} ...${card("retry")} title="Lose the answer and try again" button="Send it ${BURST} times"
                unavailable=${!retry && NOBODY_CAN_PAY}
                why="All requests carry the same idempotency key. The first one does the work, the others get its stored answer.">
                ${retry && html`${retry.customer.name} buys one ${retry.product.name}, but the shop never gets the answer. So it
                    sends the same payment again and again.`}
            </${Card}>
            <${Card} ...${card("race")} title="Take it and give it back" button="Capture and void at once"
                unavailable=${!race && NOBODY_CAN_PAY}
                why="A payment changes its status only once. Whoever comes second finds it already changed.">
                Someone buys coffee beans. The shop then captures and voids that payment at the same moment.
            </${Card}>
            <${Card} ...${card("doubleRefund")} title="Refund more than was paid" button="Refund 60% twice at once"
                unavailable=${!race && NOBODY_CAN_PAY}
                why="Both refunds read the same payment, but only one can save it. The other one sees that it changed, or that too little is left.">
                Someone buys coffee beans. The shop then gives back 60% of it, twice at the same moment. That's 120%.
            </${Card}>
            <${Card} ...${card("forge")} title="Edit a balance in the database" button="Add ${formatMoney(FORGED_CENTS)} to the shop"
                instead=${wrongBalances.length > 0 && wrongBalances.map((wrong) => html`
                    <${WrongBalance} key=${wrong.id} name=${book.accounts.get(wrong.id)?.name ?? "An older account"} wrong=${wrong}
                        running=${running} onRepair=${() => repair(wrong.id)} />`)}>
                The shop's owner gets into the database and changes the shop's balance, without a journal entry.
            </${Card}>
            <${Card} ...${card("rewrite")} title="Rewrite history" button="Make the last entry 100x larger"
                why="Entries can only be added. A trigger in the database refuses every change. Mistakes are fixed with a new entry.">
                If the balance must match the entries, why not change an entry too?
            </${Card}>
            <${Card} ...${card("skipWeek")} title="Never capture the money" button="Skip 7 days"
                result=${results.skipWeek?.ids ? expiryResult(book, results.skipWeek.ids) : results.skipWeek}
                unavailable=${held.length === 0 && "Needs a payment on hold. Buy something first."}
                why="An authorization is only valid for 7 days. A job then gives the money back.">
                The shop forgets its ${held.length === 1 ? "payment" : `${held.length || ""} payments`} on hold. Is the
                customers' money stuck forever?
            </${Card}>
            <${Card} ...${card("fakeWebhook")} title="Pretend to be the ledger" button="Send a fake webhook"
                why="Every webhook is signed with a secret that only the ledger and the shop know. Without it, the signature can only be guessed.">
                Someone tells the shop that it was paid ${formatMoney(FORGED_CENTS)}, so it sends out the goods.
            </${Card}>
            <div class="list-end" ref=${end}></div>
        </div>`;
}

/**
 * Keeps the list in place when it gets shorter, e.g. because a new result has less text. At the end of the list the
 * browser would have to scroll up then. Instead there's empty space after the last card, as much as is needed to fill
 * the view, and it goes away while scrolling up.
 */
function useSteadyEnd() {
    const list = useRef(null);
    const end = useRef(null);
    const fit = () => {
        const missing = list.current.getBoundingClientRect().bottom - end.current.getBoundingClientRect().top;
        end.current.style.height = `${Math.max(0, missing)}px`;
    };
    // Enough space before the cards change, so there's never a moment without it. Then only what's needed.
    if (end.current) end.current.style.height = "100vh";
    useLayoutEffect(fit);
    return { list, end, fit };
}

/**
 * @param unavailable why the attempt isn't possible now, or false
 * @param instead     shown in place of the button and the result
 * @param result      see experiments.js, or {failed, text} if the attempt itself didn't work
 */
function Card({ title, button, why, unavailable, instead, running, blocked, result, onRun, children }) {
    const section = useRef(null);
    const wasRunning = useRef(false);
    useEffect(() => {
        if (wasRunning.current && !running) showResult(section.current);
        wasRunning.current = running;
    }, [running]);
    return html`
        <section class="experiment" ref=${section}>
            <h3>${title}</h3>
            <p>${unavailable || children}</p>
            ${instead || html`
                <button disabled=${blocked || Boolean(unavailable)} onClick=${onRun}>${running ? "Running..." : button}</button>
                ${result && html`<${Result} result=${result} why=${why} old=${running} />`}`}
        </section>`;
}

/** Scrolls only if the result is cut off. */
function showResult(section) {
    const calm = matchMedia("(prefers-reduced-motion: reduce)").matches;
    section.querySelector(".result")?.scrollIntoView({ block: "nearest", behavior: calm ? "auto" : "smooth" });
}

/** @param old the attempt is running again. The last result stays until there's a new one, so nothing jumps. */
function Result({ result, why, old }) {
    const { ok, failed, waiting, text, quote, cells } = result;
    const verdict = result.verdict ?? (failed ? "Didn't run" : waiting ? "Working" : ok ? "The ledger held" : "The ledger broke");
    return html`
        <div class="result ${failed || waiting ? "" : ok ? "held-up" : "broken"} ${old ? "old" : ""}" role="status">
            ${cells && html`<div class="cells" aria-hidden="true">${cells.map((cell) => html`<i class=${cell}></i>`)}</div>`}
            <p><b>${verdict}.</b> ${text}</p>
            ${quote && html`<code>${quote}</code>`}
            ${ok && why && html`<p class="why">${why}</p>`}
        </div>`;
}

function WrongBalance({ name, wrong, running, onRepair }) {
    return html`
        <div class="result broken" role="status">
            <p><b>Noticed.</b> ${name} has ${formatMoney(wrong.stored)} in the database, but the journal entries add up
                to ${formatMoney(wrong.real)}.</p>
            <p class="why">The entries are the truth. The balance is only a copy of their sum, so it can be calculated again.</p>
            <button disabled=${running !== null} onClick=${onRepair}>${running === "repair" ? "Running..." : "Repair the balance"}</button>
        </div>`;
}
