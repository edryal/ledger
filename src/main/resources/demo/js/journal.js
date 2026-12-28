import { accountOf, actionOf } from "./book.js";
import { html } from "./html.js";
import { formatMoney } from "./money.js";

const SHOWN = 60;
const TITLES = {
    authorize: "Payment authorized",
    capture: "Payment captured",
    void: "Payment voided",
    expire: "Payment expired",
    refund: "Payment refunded",
};

function titleOf(book, entry) {
    const { action } = actionOf(entry);
    if (action !== "transfer") return TITLES[action] ?? action;
    // Deposits, withdrawals and transfers have the same kind of reference. The side of the bank tells them apart.
    const bank = entry.postings.find((posting) => accountOf(book, posting.account_id).kind === "bank");
    if (!bank) return "Transfer";
    return bank.direction === "DEBIT" ? "Deposit" : "Withdrawal";
}

export const JOURNAL_ICON = html`
    <svg viewBox="0 0 20 20" aria-hidden="true"><path d="M4 2.5h12v15H4zM7 6.5h6M7 10h6M7 13.5h4" /></svg>`;

/** @param onReplay (entry) => void, shows how the entry moved money */
export function Journal({ book, onReplay }) {
    const newestFirst = book.entries.slice(-SHOWN).reverse();
    return html`
        <p class="hint">Every entry has equal debits (Dr) and credits (Cr). Click one to see it again.</p>
        <div class="entries">
            ${newestFirst.map((entry) => html`
                <${Entry} key=${entry.id} book=${book} entry=${entry} onReplay=${onReplay} />`)}
        </div>`;
}

function Entry({ book, entry, onReplay }) {
    const { action } = actionOf(entry);
    return html`
        <button class="entry ${action}" title=${entry.reference} onClick=${() => onReplay(entry)}>
            <span class="head"><b>${titleOf(book, entry)}</b><time>${timeOf(entry.posted_at)}</time></span>
            <span class="description">${entry.description}</span>
            ${entry.postings.map((posting) => html`<${Posting} book=${book} posting=${posting} />`)}
        </button>`;
}

function Posting({ book, posting }) {
    const isDebit = posting.direction === "DEBIT";
    return html`
        <span class="posting ${isDebit ? "debit" : "credit"}">
            <abbr title=${isDebit ? "debit" : "credit"}>${isDebit ? "Dr" : "Cr"}</abbr>
            <span>${accountOf(book, posting.account_id).name}</span>
            <span class="money">${formatMoney(posting.amount.value)}</span>
        </span>`;
}

const timeOf = (instant) => new Date(instant).toLocaleTimeString("en-GB");
