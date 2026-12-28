import { useEffect, useRef, useState } from "preact/hooks";

import { heldPayments } from "./book.js";
import {
    BURST, doubleRefundResult, doubleSpendPlan, doubleSpendResult, fakeWebhookResult, FORGED_CENTS, NO_PROBLEMS,
    problemsOf, purchasePlan, raceResult, refundPart, retryResult, rewriteResult,
} from "./experiments.js";
import { formatMoney } from "./money.js";
import { PRODUCTS } from "./products.js";

const CHECK_MILLIS = 3000;
const COFFEE_BEANS = PRODUCTS[2];

/** Runs the attempts to break the ledger and remembers how they ended, also while another tool is open. */
export function useExperiments({ book, shop, lab, webhookCalls }) {
    const [running, setRunning] = useState(null);
    const [results, setResults] = useState({});
    const [problems, check] = useIntegrityCheck(lab);
    const shopAccount = [...book.accounts.values()].find((account) => account.kind === "shop");

    const burst = async ({ customer, product }, sameKey) => {
        const answer = await lab.burst(customer.id, product, BURST, sameKey);
        return answer.ok ? answer.body.results : Promise.reject(Failure.of(answer));
    };

    const buy = async ({ customer, product }) => {
        const answer = await shop.pay(customer.id, product.cents, product.name);
        if (!answer.ok) throw Failure.of(answer);
        if (answer.body.status !== "AUTHORIZED") throw new Failure("The payment was declined.");
        return answer.body;
    };
    const sell = async (plan) => {
        const payment = await buy(plan);
        const answer = await shop.capture(payment.id);
        if (!answer.ok) throw Failure.of(answer);
        return payment;
    };

    const attempts = {
        async doubleSpend() {
            const { customer, product } = doubleSpendPlan(book);
            // The page's balance can be a moment old, e.g. right after a top-up. The result is compared with the real one.
            const account = await lab.account(customer.id);
            if (!account.ok) throw Failure.of(account);
            const plan = { customer: { ...customer, cents: account.body.balance.value }, product };
            return doubleSpendResult(plan, await burst(plan, false));
        },
        async retry() {
            const plan = purchasePlan(book);
            return retryResult(plan, await burst(plan, true));
        },
        async race() {
            const payment = await buy(purchasePlan(book, COFFEE_BEANS));
            return raceResult(...await Promise.all([shop.capture(payment.id), shop.void(payment.id)]));
        },
        async doubleRefund() {
            const plan = purchasePlan(book, COFFEE_BEANS);
            const payment = await sell(plan);
            const refund = () => shop.refund(payment.id, refundPart(plan.product.cents));
            return doubleRefundResult(plan, await Promise.all([refund(), refund()]));
        },
        async forge() {
            const answer = await lab.forgeBalance(shopAccount.id, FORGED_CENTS);
            if (!answer.ok) throw Failure.of(answer);
            // Nothing to say yet. The integrity check has to notice it.
            return null;
        },
        async repair(accountId) {
            const answer = await lab.repairBalance(accountId);
            if (!answer.ok) throw Failure.of(answer);
            const balance = formatMoney(answer.body.stored_balance.value);
            return { ok: true, verdict: "Repaired", text: `The balance is ${balance} again, like the entries say.` };
        },
        async rewrite() {
            return rewriteResult(await lab.rewriteEntry(book.entries.at(-1).id));
        },
        async fakeWebhook() {
            const answer = await webhookCalls.fake(FORGED_CENTS);
            if ([0, 503].includes(answer.status)) throw Failure.of(answer);
            return fakeWebhookResult(answer);
        },
        async skipWeek() {
            const ids = heldPayments(book).map((payment) => payment.id);
            const answers = await Promise.all(ids.map((id) => lab.skipWeek(id)));
            const failed = answers.find((answer) => answer.status === 0 || answer.status >= 500);
            if (failed) throw Failure.of(failed);
            return { ids };
        },
    };

    /**
     * @param card where the result is shown, the name of the attempt if left out
     * @param details passed to the attempt
     */
    async function run(name, card = name, ...details) {
        setRunning(name);
        try {
            const result = await attempts[name](...details);
            setResults((all) => ({ ...all, [card]: result }));
        } catch (error) {
            if (!(error instanceof Failure)) throw error;
            setResults((all) => ({ ...all, [card]: { failed: true, text: error.message } }));
        } finally {
            // Finished only when the check has seen it, because for a changed balance that is the result.
            await check();
            setRunning(null);
        }
    }

    return { run: (name) => run(name), repair: (accountId) => run("repair", "forge", accountId), running, results, problems };
}

/** The experiment itself didn't work, which says nothing about the ledger. */
class Failure extends Error {

    static of({ status, body }) {
        return new Failure(status === 0 ? "The server can't be reached." : `The server answered ${status}. ${body?.detail ?? ""}`);
    }
}

/**
 * Asks the server's own integrity check every few seconds, so the page also notices changes made with a database tool.
 *
 * @returns [problems, check], where check asks right now
 */
function useIntegrityCheck(lab) {
    const [problems, setProblems] = useState(NO_PROBLEMS);
    const lastAsked = useRef(0);
    const check = async () => {
        const number = ++lastAsked.current;
        const { body } = await lab.health();
        // Without an answer nothing is known, so what was known stays. An older answer must not replace a newer one.
        if (body?.components && number === lastAsked.current) setProblems(problemsOf(body));
    };
    useEffect(() => {
        check();
        const timer = setInterval(() => document.visibilityState === "visible" && check(), CHECK_MILLIS);
        return () => clearInterval(timer);
    }, []);
    return [problems, check];
}
