// The page's colors. style.css has one block of Catppuccin colors per theme, chosen by <html data-theme="...">.
// A small script in index.html sets the first one before anything is drawn, so the page never flashes.
import { remember } from "./storage.js";

export const THEMES = [
    { id: "light", name: "Light", flavor: "Catppuccin Latte" },
    { id: "dark", name: "Dark", flavor: "Catppuccin Macchiato" },
    { id: "darker", name: "Darker", flavor: "Catppuccin Mocha" },
];

export const currentTheme = () => document.documentElement.dataset.theme;

export function changeTheme(id) {
    document.documentElement.dataset.theme = id;
    remember("theme", id);
}
