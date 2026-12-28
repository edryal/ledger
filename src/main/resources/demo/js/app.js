import { useEffect, useLayoutEffect, useMemo, useState } from "preact/hooks";

import { BalanceBar } from "./balance-bar.js";
import { heldPayments, movesOf, refundablePayments } from "./book.js";
import { BREAK_IT_ICON, BreakIt } from "./break-it.js";
import { countOf } from "./experiments.js";
import { html } from "./html.js";
import { Journal, JOURNAL_ICON } from "./journal.js";
import { MoneyMap } from "./money-map.js";
import { formatMoney } from "./money.js";
import { CustomerPanel, PaymentPanel, ShopPanel } from "./panels.js";
import { largestBalls, placesOf } from "./places.js";
import { REQUESTS_ICON, RequestHistory } from "./request-history.js";
import { KEPT } from "./requests.js";
import { NARROW_PAGE } from "./sidebar-width.js";
import { Sidebar } from "./sidebar.js";
import { StartOver } from "./start-over.js";
import { remember, remembered } from "./storage.js";
import { changeTheme, currentTheme, THEMES } from "./theme.js";
import { useExperiments } from "./use-experiments.js";
import { useWebhooks } from "./use-webhooks.js";
import { WebhookList, WEBHOOKS_ICON } from "./webhook-list.js";
import { needAttention } from "./webhooks.js";

let noticeCount = 0;

/**
 * The whole page, drawn from the book.
 *
 * @param shop what visitors can do, see shopApi in api.js
 * @param lab  what they can break, see labApi in api.js
 * @param webhookCalls see webhookApi in api.js
 * @param requests every request sent since the page was opened, see requests.js
 */
export function App({ book, connected, shop, lab, webhookCalls, coins, requests, onStartOver }) {
    const [selected, setSelected] = useState(null);
    const [notice, setNotice] = useState(null);
    const [mapSize, setMapSize] = useState({ width: 1000, height: 700 });
    const [wantedBalls, setWantedBalls] = useState(() => Number(remembered("balls")) || 1);
    const mostBalls = largestBalls(mapSize);
    const size = { ...mapSize, balls: Math.min(mostBalls, Math.max(1, wantedBalls)) };
    const [busy, setBusy] = useState(false);
    const [theme, setTheme] = useState(currentTheme());
    const [pageWidth, setPageWidth] = useState(innerWidth);

    useEffect(() => {
        const closeOnEscape = (event) => event.key === "Escape" && setSelected(null);
        // A click anywhere else closes the panel, except on what opens another one, and on the header
        // and the sidebar's controls.
        const closeOnClick = (event) =>
            !event.target.closest(".panel, button.account, .held, header, .strip, .hide, .resizer") && setSelected(null);
        addEventListener("keydown", closeOnEscape);
        addEventListener("click", closeOnClick);
        return () => {
            removeEventListener("keydown", closeOnEscape);
            removeEventListener("click", closeOnClick);
        };
    }, []);

    useEffect(() => {
        const measure = () => setPageWidth(innerWidth);
        addEventListener("resize", measure);
        return () => removeEventListener("resize", measure);
    }, []);
    // Not a media query, because the limit is calculated from the sidebar's and the map's smallest widths.
    useLayoutEffect(() => {
        document.documentElement.classList.toggle("narrow", pageWidth < NARROW_PAGE);
    }, [pageWidth]);

    const shopAccount = [...book.accounts.values()].find((account) => account.kind === "shop");

    // Tells the account if the request was refused.
    async function act(accountId, request) {
        const answer = await request;
        if (!answer.ok) {
            notify(accountId, answer.status === 0 ? "The server can't be reached" : answer.body?.title ?? "Refused");
        }
        return answer;
    }
    const notify = (accountId, text) => setNotice({ accountId, text, id: ++noticeCount });

    async function pay(customer, product) {
        const { body } = await act(customer.id, shop.pay(customer.id, product.cents, product.name));
        if (body?.status === "DECLINED") notify(customer.id, `Declined, ${formatMoney(product.cents)} is too much`);
    }
    const topUp = (customer, cents) => act(customer.id, shop.deposit(customer.id, cents));
    const capture = (payment) => act(payment.customerId, shop.capture(payment.id));
    const refund = (payment, cents) => act(shopAccount.id, shop.refund(payment.id, cents));
    const giveBack = (payment) => act(payment.customerId, shop.void(payment.id));

    // One request per payment, each succeeds or fails alone. The browser sends about 5 at a time.
    async function all(action) {
        setBusy(true);
        await Promise.all(heldPayments(book).map((payment) => act(payment.customerId, action(payment.id))));
        setBusy(false);
    }

    const experiments = useExperiments({ book, shop, lab, webhookCalls });
    const webhooks = useWebhooks(webhookCalls);
    const { problems } = experiments;

    const chooseTheme = (id) => {
        changeTheme(id);
        setTheme(id);
    };
    const chooseBalls = (balls) => {
        setWantedBalls(balls);
        remember("balls", balls);
    };

    const customer = selected?.type === "customer" ? book.accounts.get(selected.id) : null;
    // Gone from the list as soon as it's captured, voided or expired, and the panel closes with it.
    const payment = selected?.type === "payment" ? heldPayments(book).find((held) => held.id === selected.id) : null;
    const places = useMemo(() => placesOf([...book.accounts.values()], size),
        [book.accounts, size.width, size.height, size.balls]);
    const holds = [...places.values()].find((place) => place.kind === "holds");

    const tools = [{
        id: "journal",
        name: "Journal",
        icon: JOURNAL_ICON,
        note: `${book.entries.length} entries`,
        content: () => html`<${Journal} book=${book} onReplay=${(entry) => coins.play(movesOf(book, entry))} />`,
    }, {
        id: "break-it",
        name: "Break it",
        icon: BREAK_IT_ICON,
        alert: countOf(problems) > 0,
        content: () => html`<${BreakIt} book=${book} experiments=${experiments} />`,
    }, {
        id: "requests",
        name: "Requests",
        icon: REQUESTS_ICON,
        note: requests.length === KEPT ? `last ${KEPT}` : `${requests.length}`,
        content: () => html`<${RequestHistory} requests=${requests} />`,
    }, {
        id: "webhooks",
        name: "Webhooks",
        icon: WEBHOOKS_ICON,
        alert: needAttention(webhooks),
        content: () => html`<${WebhookList} book=${book} webhooks=${webhooks} />`,
    }];

    return html`
        <header>
            <div class="title">
                <h1>ledger</h1>
                <p>Click a customer, a payment on hold or the shop. Or try to break it.</p>
            </div>
            <${LastRequest} answer=${requests.at(-1)} />
            <span class="connection ${connected ? "on" : "off"}">${connected ? "Live" : "Reconnecting"}</span>
            <${ThemePicker} theme=${theme} onChange=${chooseTheme} />
            <${BallsSlider} balls=${size.balls} largest=${mostBalls} onChange=${chooseBalls} />
            <${StartOver} onStartOver=${onStartOver} />
        </header>
        <${MoneyMap} book=${book} places=${places} size=${size} onSize=${setMapSize} theme=${theme}
            coins=${coins} selected=${selected} onSelect=${setSelected} notice=${notice}
            wrongBalances=${problems.wrongBalances} webhooks=${webhooks}
            busy=${busy} onCaptureAll=${() => all(shop.capture)} onVoidAll=${() => all(shop.void)}>
            ${customer && html`
                <${CustomerPanel} key=${customer.id} customer=${customer} place=${places.get(customer.id)} size=${size}
                    onPay=${pay} onTopUp=${topUp} />`}
            ${selected?.type === "shop" && html`
                <${ShopPanel} name=${shopAccount.name} cents=${book.balances.get(shopAccount.id)} sales=${refundablePayments(book)}
                    nameOf=${(id) => book.accounts.get(id).name} place=${places.get(shopAccount.id)} size=${size}
                    onRefund=${refund} online=${webhooks.online} onSwitch=${webhooks.setOnline} />`}
            ${payment && html`
                <${PaymentPanel} payment=${payment} place=${holds} size=${size}
                    customerName=${book.accounts.get(payment.customerId).name}
                    loadPayment=${async (id) => (await shop.payment(id)).body}
                    onCapture=${capture} onVoid=${giveBack} />`}
        </${MoneyMap}>
        <${Sidebar} tools=${tools} pageWidth=${pageWidth} />
        <${BalanceBar} book=${book} problems=${problems} />`;
}

function ThemePicker({ theme, onChange }) {
    return html`
        <div class="themes" role="group" aria-label="Theme">
            ${THEMES.map(({ id, name, flavor }) => html`
                <button key=${id} title=${flavor} aria-pressed=${theme === id} onClick=${() => onChange(id)}>${name}</button>`)}
        </div>`;
}

function BallsSlider({ balls, largest, onChange }) {
    const percent = Math.round(balls * 100);
    return html`
        <label class="balls" title=${largest === 1 ? "The map is too small for larger balls" : `${percent}%`}>
            Ball size
            <input type="range" min="100" max=${Math.round(largest * 100)} step="5" value=${percent}
                aria-valuetext="${percent}%" disabled=${largest === 1}
                onInput=${(event) => onChange(event.target.valueAsNumber / 100)} />
        </label>`;
}

function LastRequest({ answer }) {
    if (!answer) return html`<code class="request"></code>`;
    const { method, path, status, millis } = answer;
    return html`
        <code class="request" title=${path}>
            <span class="path">${method} ${path}</span>
            <b class=${answer.ok ? "ok" : "refused"}>${status || "no answer"}</b> ${millis} ms
        </code>`;
}
