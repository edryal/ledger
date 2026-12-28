import { useEffect, useRef, useState } from "preact/hooks";

import { failing } from "./webhooks.js";

const REFRESH_MILLIS = 1000;

/**
 * The shop's webhooks, asked every second, because the ledger sends and retries them by itself.
 *
 * @param api see webhookApi in api.js
 * @returns {online, received: Map of event ID to {signature, times}, deliveries, waiting, setOnline, retryNow, sendAgain}
 */
export function useWebhooks(api) {
    const [state, setState] = useState({ online: true, received: new Map(), deliveries: [], waiting: 0 });
    const lastAsked = useRef(0);
    const refresh = async () => {
        const number = ++lastAsked.current;
        const [shop, recent, pending] = await Promise.all([api.shop(), api.recent(), api.pending()]);
        // Without an answer nothing is known, so what was known stays. An older answer must not replace a newer one.
        if (![shop, recent, pending].every((answer) => answer.ok) || number !== lastAsked.current) return;
        setState({
            online: shop.body.online,
            received: new Map(shop.body.received.map((received) => [received.event_id, received])),
            deliveries: recent.body.data,
            waiting: failing(pending.body.data).length,
        });
    };
    useEffect(() => {
        refresh();
        const timer = setInterval(() => document.visibilityState === "visible" && refresh(), REFRESH_MILLIS);
        return () => clearInterval(timer);
    }, []);

    const then = (request) => async (...details) => {
        await request(...details);
        await refresh();
    };
    return {
        ...state,
        setOnline: then(api.setOnline),
        retryNow: then(api.retryNow),
        sendAgain: then(api.sendAgain),
    };
}
