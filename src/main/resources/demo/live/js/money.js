// Amounts are whole cents everywhere, as in the API. They only become decimals here, as text.
const euros = new Intl.NumberFormat("en-IE", { style: "currency", currency: "EUR" });

export function formatMoney(cents) {
    return euros.format(cents / 100);
}

/** Without the currency, for small places. */
export function formatAmount(cents) {
    return (cents / 100).toFixed(2);
}
