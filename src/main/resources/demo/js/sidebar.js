// The sidebar on the right, like the tool windows of an IDE: a strip with a button per tool, one tool open at a time,
// and an edge to drag.
import { useRef, useState } from "preact/hooks";

import { html } from "./html.js";
import { largestWidth, possibleWidth, SMALLEST, USUAL } from "./sidebar-width.js";
import { remember, remembered } from "./storage.js";

const KEYBOARD_STEP = 20;
const CLOSED = "none";

/**
 * @param tools     [{id, name, icon, note, alert, content}], content is a function, only called when the tool is open.
 *                  With alert its button has a red dot.
 */
export function Sidebar({ tools, pageWidth }) {
    const [openId, setOpenId] = useState(() => remembered("sidebar-tool") ?? tools[0].id);
    // The wanted width stays as it was in a small window, and comes back when there's room again.
    const [wanted, setWanted] = useState(() => Number(remembered("sidebar-width")) || USUAL);
    const width = possibleWidth(wanted, pageWidth);
    const tool = tools.find((candidate) => candidate.id === openId);

    const open = (id) => {
        setOpenId(id);
        remember("sidebar-tool", id);
    };
    const resize = (chosen) => {
        const possible = possibleWidth(chosen, pageWidth);
        setWanted(possible);
        remember("sidebar-width", possible);
    };

    return html`
        <div class="sidebar">
            ${tool && html`
                <${Resizer} width=${width} largest=${largestWidth(pageWidth)} onResize=${resize} />
                <aside class="tool" style=${{ "--width": `${width}px` }} aria-label=${tool.name}>
                    <h2>
                        ${tool.name} <span>${tool.note}</span>
                        <button class="hide" title="Hide" aria-label="Hide ${tool.name}" onClick=${() => open(CLOSED)}>×</button>
                    </h2>
                    ${tool.content()}
                </aside>`}
            <nav class="strip" aria-label="Tools">
                ${tools.map(({ id, name, icon, alert }) => html`
                    <button key=${id} aria-expanded=${id === openId} title=${id === openId ? `Hide ${name}` : `Show ${name}`}
                        onClick=${() => open(id === openId ? CLOSED : id)}>${icon}<span>${name}</span>${alert && html`<i class="alert" role="img" aria-label="needs attention"></i>`}</button>`)}
            </nav>
        </div>`;
}

/** The left edge. Drag it, use the arrow keys, or double-click for the usual width. */
function Resizer({ width, largest, onResize }) {
    const drag = useRef(null);
    const start = (event) => {
        if (event.button !== 0) return;
        // The edge now gets all pointer events, also when the pointer is faster and leaves it.
        event.currentTarget.setPointerCapture(event.pointerId);
        drag.current = { x: event.clientX, width };
    };
    const move = (event) => {
        if (drag.current) onResize(drag.current.width + drag.current.x - event.clientX);
    };
    const end = () => {
        drag.current = null;
    };
    const step = (event) => {
        const change = { ArrowLeft: KEYBOARD_STEP, ArrowRight: -KEYBOARD_STEP }[event.key];
        if (!change) return;
        event.preventDefault();
        onResize(width + change);
    };
    return html`
        <div class="resizer" role="separator" aria-orientation="vertical" aria-label="Width of the sidebar" tabindex="0"
            aria-valuemin=${SMALLEST} aria-valuemax=${largest} aria-valuenow=${width}
            title="Drag to resize, double-click to reset"
            onPointerDown=${start} onPointerMove=${move} onPointerUp=${end} onPointerCancel=${end}
            onDblClick=${() => onResize(USUAL)} onKeyDown=${step}></div>`;
}
