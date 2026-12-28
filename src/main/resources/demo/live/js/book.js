// The page's own copy of the ledger. It's built only from journal entries: balances and open payments are never asked
// from the server. That works because the journal is the truth and everything else can be derived from it.
//
// Pure functions without any browser code. Tests: tools/demo-tests/book.test.mjs

/** Accounts that aren't part of this economy, e.g. a payment sent with curl from another wallet. */
export const OTHERS = "others";

/** Where money comes from and goes to when it enters or leaves the ledger, e.g. a customer's card. Not an account. */
export const OUTSIDE = "outside";

/** @param accounts [{id, name, kind}] where kind is bank, holds, fees, shop or customer */
export function openBook(accounts) {
    const all = [...accounts, { id: OTHERS, name: "Others", kind: OTHERS }];
    return {
        accounts: new Map(all.map((account) => [account.id, account])),
        balances: new Map(all.map((account) => [account.id, 0])),
        payments: new Map(),
        entries: [],
        knownIds: new Set(),
        debits: 0,
        credits: 0,
    };
}

/**
 * Adds journal entries to the book. Entries it already has, and those of other economies, are skipped.
 *
 * @returns {book, added} a new book, the old one doesn't change, and the entries that were added
 */
export function post(book, entries) {
    const next = {
        ...book,
        balances: new Map(book.balances),
        payments: new Map(book.payments),
        knownIds: new Set(book.knownIds),
    };
    const added = [];
    for (const entry of entries) {
        if (next.knownIds.has(entry.id) || !belongsHere(book, entry)) continue;
        next.knownIds.add(entry.id);
        added.push(entry);
        for (const posting of entry.postings) applyPosting(next, posting);
        applyToPayment(next, entry);
    }
    next.entries = [...book.entries, ...added];
    return { book: next, added };
}

function belongsHere(book, entry) {
    return entry.postings.some((posting) => ["customer", "shop"].includes(book.accounts.get(posting.account_id)?.kind));
}

function applyPosting(book, { account_id, direction, amount }) {
    const account = accountOf(book, account_id);
    book.balances.set(account.id, book.balances.get(account.id) + changeOf(account, direction, amount.value));
    if (direction === "DEBIT") book.debits += amount.value;
    else book.credits += amount.value;
}

/** What a posting does to the balance: the amount, or minus the amount. */
function changeOf(account, direction, cents) {
    // The bank account is an asset, debits increase it. All others are owed to someone or earned, credits increase them.
    const increases = (direction === "DEBIT") === (account.kind === "bank");
    return increases ? cents : -cents;
}

export function accountOf(book, accountId) {
    return book.accounts.get(accountId) ?? book.accounts.get(OTHERS);
}

// The reference says what happened, e.g. payment:<id>:capture.
export function actionOf(entry) {
    const [kind, id, action] = entry.reference.split(":");
    return kind === "payment" ? { action, paymentId: id } : { action: kind, paymentId: null };
}

const STATUS_AFTER = { void: "VOIDED", expire: "EXPIRED" };

function applyToPayment(book, entry) {
    const { action, paymentId } = actionOf(entry);
    if (action === "authorize") {
        const debit = entry.postings.find((posting) => posting.direction === "DEBIT");
        book.payments.set(paymentId, {
            id: paymentId,
            customerId: accountOf(book, debit.account_id).id,
            amount: debit.amount.value,
            description: entry.description,
            status: "AUTHORIZED",
            slot: firstFreeSlot(book),
        });
    } else if (book.payments.has(paymentId)) {
        const payment = book.payments.get(paymentId);
        book.payments.set(paymentId, { ...payment, ...changeBy(book, action, entry, payment) });
    }
}

/** What an entry changes about a payment that's already in the book. */
function changeBy(book, action, entry, payment) {
    const amountOf = (kind) => entry.postings
        .filter((posting) => accountOf(book, posting.account_id).kind === kind)
        .reduce((sum, posting) => sum + posting.amount.value, 0);
    if (action === "capture") {
        return { status: "CAPTURED", fee: amountOf("fees"), refunded: 0, soldAs: book.knownIds.size };
    }
    if (action === "refund") {
        const refunded = payment.refunded + amountOf("shop");
        return { status: refunded === payment.amount ? "REFUNDED" : "PARTIALLY_REFUNDED", refunded };
    }
    return { status: STATUS_AFTER[action] ?? payment.status };
}

// A payment keeps its place on the map until it's captured or given back. Then the next new payment can have it.
function firstFreeSlot(book) {
    const taken = new Set(heldPayments(book).map((payment) => payment.slot));
    let slot = 0;
    while (taken.has(slot)) slot++;
    return slot;
}

/** Payments whose money waits in the holds account, oldest first. */
export function heldPayments(book) {
    return [...book.payments.values()].filter((payment) => payment.status === "AUTHORIZED");
}

/** Captured payments that can still be refunded, at least partly. The one captured last is first. */
export function refundablePayments(book) {
    return [...book.payments.values()]
        .filter((payment) => ["CAPTURED", "PARTIALLY_REFUNDED"].includes(payment.status))
        .sort((a, b) => b.soldAs - a.soldAs);
}

/**
 * How an entry moves money: from the accounts that get less to the ones that get more. A capture takes from one account
 * and gives to two, so it's two moves.
 *
 * In a deposit both accounts get more: the bank account holds the money, and the wallet says whose it is. Nothing inside
 * the ledger got less, so both moves come from outside. A withdrawal is the same in the other direction.
 *
 * @returns [{from, to, amount}] with account IDs, or OUTSIDE
 */
export function movesOf(book, entry) {
    const less = [];
    const more = [];
    for (const { account_id, direction, amount } of entry.postings) {
        const account = accountOf(book, account_id);
        const change = changeOf(account, direction, amount.value);
        (change < 0 ? less : more).push({ account: account.id, left: Math.abs(change) });
    }

    const moves = [];
    while (less.length > 0 && more.length > 0) {
        const amount = Math.min(less[0].left, more[0].left);
        moves.push({ from: less[0].account, to: more[0].account, amount });
        less[0].left -= amount;
        more[0].left -= amount;
        if (less[0].left === 0) less.shift();
        if (more[0].left === 0) more.shift();
    }
    more.forEach(({ account, left }) => moves.push({ from: OUTSIDE, to: account, amount: left }));
    less.forEach(({ account, left }) => moves.push({ from: account, to: OUTSIDE, amount: left }));
    return moves;
}

/** The money in the bank, and everyone it belongs to. The two are always equal. */
export function ownership(book) {
    const total = (kind) => [...book.accounts.values()]
        .filter((account) => account.kind === kind)
        .reduce((sum, account) => sum + book.balances.get(account.id), 0);
    return {
        bank: total("bank"),
        owners: ["customer", "holds", "shop", "fees", OTHERS].map((kind) => ({ kind, amount: total(kind) })),
    };
}
