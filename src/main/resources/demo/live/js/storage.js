// What the page remembers for the next visit. Storage can be turned off in the browser, then it forgets.

export function remember(key, value) {
    try {
        localStorage.setItem("ledger-demo-" + key, value);
    } catch {
        // The choice lasts until the page is closed.
    }
}

/** @returns the remembered text, or null */
export function remembered(key) {
    try {
        return localStorage.getItem("ledger-demo-" + key);
    } catch {
        return null;
    }
}
