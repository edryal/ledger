// How wide the sidebar can be. No browser code. Tests: tools/demo-tests/sidebar-width.test.mjs

export const SMALLEST = 260;
export const LARGEST = 640;
export const USUAL = 340;
/** The strip with the buttons and the sidebar's border, always visible. The widths are also in style.css. */
export const STRIP = 65;
/** Narrower than this, the labels on the map would overlap. */
export const SMALLEST_MAP = 760;

/** Narrower than this there's no room for the sidebar next to the map, so it goes below. */
export const NARROW_PAGE = SMALLEST_MAP + SMALLEST + STRIP;

/** The largest width that leaves enough room for the map. */
export function largestWidth(pageWidth) {
    return Math.max(SMALLEST, Math.min(LARGEST, pageWidth - STRIP - SMALLEST_MAP));
}

/** @returns the wanted width, or the closest possible one */
export function possibleWidth(wanted, pageWidth) {
    const width = Number.isFinite(wanted) ? wanted : USUAL;
    return Math.round(Math.min(largestWidth(pageWidth), Math.max(SMALLEST, width)));
}
