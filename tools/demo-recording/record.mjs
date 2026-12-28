// Clicks through the live demo in Chromium, checks what the page and the API say, and turns the screen recording into
// GIFs in docs/demo/. Doubles as an end-to-end test: it exits with 1 if anything is off, and then writes no GIF.
//
// Needs the app running with the demo profile, and ffmpeg and Chromium installed:
//   ./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
//   cd tools/demo-recording && npm install && npm run record
//
// Environment: BASE_URL (default http://localhost:8081), CHROMIUM (default /usr/bin/chromium).

import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";

const baseUrl = process.env.BASE_URL ?? "http://localhost:8081";
const executablePath = process.env.CHROMIUM ?? "/usr/bin/chromium";
const outputDirectory = join(dirname(fileURLToPath(import.meta.url)), "..", "..", "docs", "demo");
const viewport = { width: 1280, height: 760 };

// `prepare` runs before the recording starts, `play` is what the GIF shows. Each scene has its own fresh customers.
const scenes = [
    { file: "pay.gif", tool: "Journal", play: payAndRefund },
    { file: "break-it.gif", tool: "Break it", play: spendTwice },
    { file: "forged-balance.gif", tool: "Break it", prepare: sellCoffeeBeans, play: forgeBalance },
    { file: "shop-offline.gif", tool: "Webhooks", play: shopOffline },
    // Only checked, not recorded.
    { tool: "Break it", prepare: buyTwoThings, play: otherAttacks },
];

async function payAndRefund() {
    await buy("Ana", "Coffee beans");
    await pause(1200);
    await settle("Capture");
    await pause(1500);
    await click(page.locator("button.account.shop"));
    await click(page.locator(".sales button", { hasText: "Coffee beans" }));
    await moveTo(page.locator(".refund input"));
    await page.locator(".refund input").fill("1000");
    await pause(500);
    await click(page.locator(".refund button.give"));
    await page.locator(".sales small", { hasText: "€10.00 refunded" }).waitFor();
    await pause(1300);
    await page.keyboard.press("Escape");
    await buy("Carol", "Cheesecake");
    await pause(1200);
    await settle("Void");
    await pause(1200);
    checkText(await text(page.locator("button.account.shop")), "€15.38", "the shop has its earnings minus the refund");
    checkText(await text(customer("Ana")), "€104.01", "Ana paid 25.99 and got 10.00 back");
    checkText(await text(customer("Carol")), "€200.00", "Carol got everything back");
}

async function spendTwice() {
    await attack("Spend the same money twice");
    await pause(3000);
    // The same burst as bars, one per request.
    await click(page.locator(".strip button", { hasText: "Requests" }));
    await click(page.locator(".call > button", { hasText: "payment-bursts" }).first());
    await page.locator(".burst li").first().waitFor();
    await pause(1200);
    // To the first bars, so the accepted and the declined ones are both in the picture.
    await page.locator(".burst").evaluate((bars) => bars.scrollIntoView({ block: "start", behavior: "smooth" }));
    await pause(1500);
}

async function forgeBalance() {
    const forge = card("Edit a balance in the database");
    await click(forge.locator("button"));
    const repair = forge.locator("button", { hasText: "Repair" });
    await repair.waitFor();
    checkText(await text(forge.locator(".result")), "Noticed", "the forged balance is noticed");
    await pause(2200);
    await click(repair);
    await repair.waitFor({ state: "detached" });
    await pause(1200);
    await attack("Rewrite history");
}

async function shopOffline() {
    const onlineSwitch = page.locator("[role=switch]");
    await click(onlineSwitch);
    await page.locator(".account.offline").waitFor();
    await buy("Ana", "Coffee beans");
    await pause(1200);
    // The money moves when the shop captures, whether or not it can be told about it.
    await settle("Capture");
    await page.locator("button.account.shop", { hasText: "€25.38" }).waitFor();
    await page.locator(".progress.failed").nth(1).waitFor();
    await pause(2000);
    await click(onlineSwitch);
    await page.locator(".account.offline").waitFor({ state: "detached" });
    await pause(700);
    await click(page.locator("button.now", { hasText: "Retry now" }));
    await page.locator(".progress.delivered").nth(1).waitFor();
    for (const progress of await page.locator(".progress").allInnerTexts()) {
        checkText(progress, "Delivered on try 2", "the webhook arrived once the shop was back");
    }
}

async function otherAttacks() {
    await attack("Never capture the money");
    // The numbers on the map count up and down for a moment.
    await page.locator(".hold-area > .label", { hasText: "€0.00" }).waitFor();
    await attack("Lose the answer and try again");
    await attack("Take it and give it back");
    await attack("Refund more than was paid");
    await attack("Pretend to be the ledger", "Refused");
}

async function sellCoffeeBeans() {
    await buy("Ana", "Coffee beans");
    await settle("Capture");
    await pause(1500);
}

async function buyTwoThings() {
    await buy("Ana", "Coffee beans");
    await buy("Carol", "Cheesecake");
    await pause(1500);
}

/** Runs one card of "Break it" and expects that it didn't work. */
async function attack(title, expected = "The ledger held") {
    await click(card(title).locator("button"));
    const verdict = card(title).locator(".result.held-up:not(.old)");
    await verdict.waitFor();
    checkText(await text(verdict), expected, title);
}

function card(title) {
    return page.locator(".experiment", { hasText: title });
}

function customer(name) {
    return page.locator("button.account.customer", { hasText: new RegExp("^" + name) });
}

async function buy(name, product) {
    await click(customer(name));
    await click(page.locator(".panel button", { hasText: new RegExp("^" + product + "\\s*€") }));
    await page.locator(".held", { hasText: /./ }).last().waitFor();
    await page.keyboard.press("Escape");
}

/** Captures or voids the payment on hold. */
async function settle(action) {
    await click(page.locator(".held").first());
    await click(page.locator(".panel button", { hasText: action + ":" }));
    await page.locator(".held").waitFor({ state: "detached" });
}

async function click(locator) {
    await moveTo(locator);
    await pause(250);
    await page.mouse.down();
    await pause(80);
    await page.mouse.up();
    await pause(350);
}

async function moveTo(locator) {
    await locator.waitFor();
    await locator.scrollIntoViewIfNeeded();
    const box = await locator.boundingBox();
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2, { steps: 25 });
}

async function text(locator) {
    return (await locator.innerText()).replace(/\s+/g, " ");
}

function pause(millis) {
    return page.waitForTimeout(millis);
}

function checkText(actual, expected, message) {
    check(actual.includes(expected), `${message} ("${expected}" in "${actual}")`);
}

function check(condition, message) {
    if (!condition) throw new Error(message);
    console.log("ok: " + message);
}

async function getJson(path) {
    const response = await fetch(baseUrl + path);
    return { status: response.status, body: await response.json() };
}

// A browser without a window draws no mouse pointer, so the recording gets its own.
function drawPointer() {
    addEventListener("DOMContentLoaded", () => {
        const pointer = document.createElement("div");
        pointer.innerHTML = `<svg width="22" height="28" viewBox="0 0 22 28">
            <path d="M2 2v20l5-4.5 3.5 8 4-1.8-3.5-7.7h7z" fill="#fff" stroke="#111" stroke-width="1.6" stroke-linejoin="round"/></svg>`;
        pointer.style.cssText = "position:fixed;left:-40px;top:0;z-index:9999;pointer-events:none;transform-origin:2px 2px";
        document.body.append(pointer);
        addEventListener("mousemove", (event) => {
            pointer.style.left = event.clientX - 2 + "px";
            pointer.style.top = event.clientY - 2 + "px";
        }, true);
        addEventListener("mousedown", () => pointer.style.transform = "scale(0.75)", true);
        addEventListener("mouseup", () => pointer.style.transform = "", true);
    });
}

// Chrome's screencast sends a frame each time the screen changes, with the time it was drawn. That needs no extra
// download, unlike Playwright's own video recording.
const frameDirectory = mkdtempSync(join(tmpdir(), "ledger-demo-"));
const frames = [];
const clips = [];
const pageErrors = [];
const browser = await chromium.launch({ executablePath });
const context = await browser.newContext({ viewport, colorScheme: "dark" });
const page = await context.newPage();

try {
    page.setDefaultTimeout(15_000);
    page.on("pageerror", (error) => pageErrors.push(error.message));
    await page.addInitScript(drawPointer);
    const screencast = await context.newCDPSession(page);
    screencast.on("Page.screencastFrame", async ({ data, metadata, sessionId }) => {
        const file = join(frameDirectory, `frame-${String(frames.length).padStart(5, "0")}.jpg`);
        writeFileSync(file, Buffer.from(data, "base64"));
        frames.push({ file, millis: metadata.timestamp * 1000 });
        await screencast.send("Page.screencastFrameAck", { sessionId }).catch(() => { });
    });
    await screencast.send("Page.startScreencast", { format: "jpeg", quality: 92, everyNthFrame: 1 });

    for (const scene of scenes) {
        const economy = await fetch(baseUrl + "/demo/api/economy", { method: "POST" });
        check(economy.ok, `new customers for ${scene.play.name}`);
        await page.goto(baseUrl + "/demo/live");
        await customer("Elena").waitFor();
        const tool = page.locator(".strip button", { hasText: scene.tool });
        if (await tool.getAttribute("aria-expanded") !== "true") await click(tool);
        await scene.prepare?.();
        if (!scene.file) {
            await scene.play();
            continue;
        }
        await page.mouse.move(640, 640);
        await pause(1500);

        const startedAt = Date.now();
        await pause(600);
        await scene.play();
        // Long enough to read the result before the GIF starts again.
        await pause(2000);
        clips.push({ file: scene.file, startedAt, endedAt: Date.now() });
    }
    await screencast.send("Page.stopScreencast");
    check(pageErrors.length === 0, "no errors on the page " + JSON.stringify(pageErrors));

    const health = await getJson("/actuator/health");
    check(health.status === 200 && health.body.status === "UP", "health is UP after the demo");
    check(health.body.components.ledger.status === "UP", "ledger check is UP, so the forged balance was repaired");
    check(health.body.components.payments.status === "UP", "holds equal open authorizations");

    const journal = await getJson("/v1/journal-entries?limit=100");
    const unbalanced = journal.body.data.filter((entry) => {
        const sum = (direction) => entry.postings
            .filter((posting) => posting.direction === direction)
            .reduce((total, posting) => total + posting.amount.value, 0);
        return sum("DEBIT") !== sum("CREDIT");
    });
    check(unbalanced.length === 0, `the last ${journal.body.data.length} journal entries are all balanced`);

    mkdirSync(outputDirectory, { recursive: true });
    for (const clip of clips) {
        toGif(clip.startedAt, clip.endedAt, join(outputDirectory, clip.file));
    }
} catch (error) {
    console.error("FAILED: " + error.message);
    process.exitCode = 1;
} finally {
    await browser.close();
    rmSync(frameDirectory, { recursive: true, force: true });
}

// Frames only come when the screen changes, so each one is shown until the next. ffmpeg's concat format takes a
// duration per frame.
function toGif(startMillis, endMillis, output) {
    const firstIndex = Math.max(0, frames.findLastIndex((frame) => frame.millis <= startMillis));
    const clipFrames = frames.slice(firstIndex).filter((frame, index) => index === 0 || frame.millis <= endMillis);
    const lines = clipFrames.map((frame, index) => {
        const next = clipFrames[index + 1]?.millis ?? endMillis;
        const from = Math.max(frame.millis, startMillis);
        return `file '${frame.file}'\nduration ${(Math.max(next - from, 1) / 1000).toFixed(3)}`;
    });
    // The concat format ignores the last frame's duration unless the frame is listed once more.
    lines.push(`file '${clipFrames.at(-1).file}'`);
    const list = output + ".frames.txt";
    writeFileSync(list, lines.join("\n") + "\n");

    // Two passes: the first finds a 256-color palette for the clip, the second uses it, so the GIF stays sharp.
    const input = ["-f", "concat", "-safe", "0", "-i", list];
    const filters = "fps=10,scale=1080:-1:flags=lanczos";
    const palette = output + ".palette.png";
    execFileSync("ffmpeg", ["-y", "-loglevel", "error", ...input, "-vf", `${filters},palettegen=stats_mode=diff`, palette]);
    execFileSync("ffmpeg", [
        "-y", "-loglevel", "error", ...input, "-i", palette,
        "-lavfi", `${filters} [frames]; [frames][1:v] paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle`,
        output,
    ]);
    rmSync(palette);
    rmSync(list);
    console.log(`wrote ${output} (${((endMillis - startMillis) / 1000).toFixed(1)} s, ${clipFrames.length} frames)`);
}
