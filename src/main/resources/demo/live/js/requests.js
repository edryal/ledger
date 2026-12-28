// The history of the requests this page sent, and how to describe one.
//
// Pure functions without any browser code. Tests: tools/demo-tests/requests.test.mjs

/** Older requests are forgotten, so a page that's open all day doesn't get slow. */
export const KEPT = 200;

/** @returns a new list, in the order the answers arrived */
export const addRequest = (requests, request) => [...requests, request].slice(-KEPT);

const UUID = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/g;

/** The path with only the start of each ID, e.g. /v1/payments/0b1c2d3e.../capture. */
export const shortPath = (path) => path.replace(UUID, (id) => `${id.slice(0, 8)}...`);

/** What came of it in a few words, or null if there's nothing to add to the status code. */
export function outcomeOf({ status, body }) {
    if (status === 0) return "The server can't be reached";
    if (body?.results) return `${body.results.length} payments at once`;
    return body?.title ?? body?.status ?? null;
}

/** JSON for reading. API keys are shortened, so they don't end up in a screenshot. */
export function readable(json) {
    return JSON.stringify(json, (name, value) => (name === "api_key" ? hideKey(value) : value), 2);
}

/** The headers for reading, one per line. */
export function readableHeaders(headers) {
    return Object.entries(headers)
        .map(([name, value]) => `${name}: ${name === "Authorization" ? hideKey(value) : value}`)
        .join("\n");
}

const hideKey = (text) => text.replace(/(sk_test_[\w-]{4})[\w-]+/, "$1...");

/**
 * The requests inside a burst, in the order they were answered, for drawing them as bars on one time scale. It goes from
 * the first request sent to the last answer. Before that the server only prepares the requests.
 *
 * @param results from the burst endpoint
 * @returns [{index, status, outcome, millis, start, width}], start and width in percent of the scale
 */
export function barsOf(results) {
    const first = Math.min(...results.map((result) => result.started_micros));
    const last = Math.max(...results.map((result) => result.finished_micros));
    const percent = (micros) => (100 * micros) / Math.max(1, last - first);
    return [...results]
        .sort((a, b) => a.finished_micros - b.finished_micros || a.index - b.index)
        .map((result) => {
            const micros = result.finished_micros - result.started_micros;
            return {
                index: result.index,
                status: result.http_status,
                outcome: result.replayed ? "REPEATED" : result.payment_status ?? "FAILED",
                millis: micros / 1000,
                start: percent(result.started_micros - first),
                width: percent(micros),
            };
        });
}
