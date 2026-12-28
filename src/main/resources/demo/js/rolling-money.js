import { useEffect, useRef, useState } from "preact/hooks";

import { TRAVEL_MILLIS } from "./coins.js";
import { html } from "./html.js";
import { formatMoney } from "./money.js";

const ROLL_MILLIS = 350;

/** An amount that counts up or down to its new value. An increase waits until the coins have arrived. */
export function RollingMoney({ cents }) {
    const [shown, setShown] = useState(cents);
    const latest = useRef(cents);
    const arrivesAt = useRef(0);

    useEffect(() => {
        const from = latest.current;
        if (from === cents) return undefined;
        const now = performance.now();
        // Coins that are already on their way arrive when they arrive, more coins behind them don't delay them.
        if (cents > from && arrivesAt.current < now) arrivesAt.current = now + TRAVEL_MILLIS;
        const startsAt = cents > from ? arrivesAt.current : now;
        let frame = requestAnimationFrame(function roll(time) {
            const progress = Math.min(1, Math.max(0, (time - startsAt) / ROLL_MILLIS));
            latest.current = Math.round(from + (cents - from) * progress);
            setShown(latest.current);
            if (progress < 1) frame = requestAnimationFrame(roll);
        });
        return () => cancelAnimationFrame(frame);
    }, [cents]);

    return html`<span class="money">${formatMoney(shown)}</span>`;
}
