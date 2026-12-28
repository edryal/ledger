import { OTHERS, ownership } from "./book.js";
import { countOf } from "./experiments.js";
import { html } from "./html.js";
import { formatMoney } from "./money.js";

const NAMES = { customer: "Wallets", holds: "On hold", shop: "Shop", fees: "Fees", [OTHERS]: "Others" };

/**
 * The money at the bank equals what everyone owns: as an equation, and as two bars on the same scale that always end
 * at the same place. Next to them is what the server's integrity check says. The amounts are only in the equation, because a small part of a bar has no room for text.
 */
export function BalanceBar({ book, problems }) {
    const { bank, owners } = ownership(book);
    const owned = owners.reduce((sum, owner) => sum + owner.amount, 0);
    const scale = Math.max(bank, owned, 1);
    const width = (cents) => ({ width: `${100 * Math.max(0, cents) / scale}%` });
    const balanced = bank === owned && book.debits === book.credits;
    const count = countOf(problems);
    // Others are rare, the rest are always shown, also with nothing in them.
    const terms = owners.filter((owner) => owner.kind !== OTHERS || owner.amount !== 0);

    return html`
        <footer class="balance" aria-label="The money at the bank equals what everyone owns">
            <div class="equation">
                <${Term} kind="bank" name="Bank" cents=${bank} />
                ${terms.map((owner, index) => html`
                    <span key=${owner.kind} class="operand">
                        <span class="operator">${index > 0 ? "+" : balanced ? "=" : "≠"}</span>
                        <${Term} kind=${owner.kind} name=${NAMES[owner.kind]} cents=${owner.amount} />
                    </span>`)}
            </div>
            <div class="bars" aria-hidden="true">
                <div class="bar" style=${width(bank)}><div class="part bank" style=${{ flexGrow: 1 }}></div></div>
                <div class="bar" style=${width(owned)}>
                    ${owners.filter((owner) => owner.amount > 0).map((owner) => html`
                        <div key=${owner.kind} class="part ${owner.kind}" style=${{ flexGrow: owner.amount }}></div>`)}
                </div>
            </div>
            <span class="verdict ${balanced && count === 0 ? "yes" : "no"}" role="status">
                ${count > 0 ? "Integrity check failed" : balanced ? "Balanced" : "Out of balance"}
                <small>${count > 0 ? describe(problems) : html`debits ${formatMoney(book.debits)} ${balanced ? "=" : "≠"} credits ${formatMoney(book.credits)}`}</small>
            </span>
        </footer>`;
}

function describe({ wrongBalances, others }) {
    if (others.length > 0) return others[0];
    return wrongBalances.size === 1 ? "1 balance doesn't match its entries" : `${wrongBalances.size} balances don't match their entries`;
}

function Term({ kind, name, cents }) {
    return html`<span class="term ${kind}">${name} <b class="money">${formatMoney(cents)}</b></span>`;
}
