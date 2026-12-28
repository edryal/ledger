// Connects htm to Preact: html`<b>hi</b>` creates the same element as JSX would, without a compiler.
import { h } from "preact";
import htm from "htm";

export const html = htm.bind(h);
