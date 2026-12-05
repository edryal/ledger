// Plays every scene of the demo dashboard in Chromium, checks the result through the API, and turns the screen
// recording into GIFs in docs/demo/. Doubles as an end-to-end smoke test: it exits with 1 if anything is off.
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
const viewport = { width: 1440, height: 860 };

const clips = [
    { scene: "Payment lifecycle", file: "lifecycle.gif" },
    { scene: "No double spending", file: "double-spend.gif" },
    { scene: "Retry storm", file: "retry-storm.gif" },
    { scene: "Tamper detection", file: "tamper.gif" },
    { scene: "Expiry", file: "expiry.gif" },
];

function check(condition, message) {
    if (!condition) {
        console.error("FAILED: " + message);
        process.exit(1);
    }
    console.log("ok: " + message);
}

async function getJson(path) {
    const response = await fetch(baseUrl + path);
    return { status: response.status, body: await response.json() };
}

// Chrome's screencast sends a frame each time the screen changes, with the time it was drawn. That needs no extra
// download, unlike Playwright's own video recording.
const frameDirectory = mkdtempSync(join(tmpdir(), "ledger-demo-"));
const frames = [];
const browser = await chromium.launch({ executablePath });
const context = await browser.newContext({ viewport });
const page = await context.newPage();
const screencast = await context.newCDPSession(page);
screencast.on("Page.screencastFrame", async ({ data, metadata, sessionId }) => {
    const file = join(frameDirectory, `frame-${String(frames.length).padStart(5, "0")}.jpg`);
    writeFileSync(file, Buffer.from(data, "base64"));
    frames.push({ file, millis: metadata.timestamp * 1000 });
    await screencast.send("Page.screencastFrameAck", { sessionId }).catch(() => { });
});
await screencast.send("Page.startScreencast", { format: "jpeg", quality: 92, everyNthFrame: 1 });

page.on("pageerror", (error) => console.error("page error: " + error.message));
await page.goto(baseUrl + "/demo?autoplay");
await page.waitForFunction(() => ["done", "failed"].includes(document.body.dataset.status), null, { timeout: 180_000 });
// A last look at the final screen.
await page.waitForTimeout(2000);
const state = await page.evaluate(() => window.demoState);

await screencast.send("Page.stopScreencast");
await context.close();
await browser.close();

check(state.failures.length === 0, "no scene failed " + JSON.stringify(state.failures));
check(state.scenesDone.length === clips.length, `all ${clips.length} scenes ran: ${state.scenesDone.join(", ")}`);

const health = await getJson("/actuator/health");
check(health.status === 200 && health.body.status === "UP", "health is UP after the demo");
check(health.body.components.ledger.status === "UP", "ledger check is UP, so the tampered balance was repaired");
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
    const timing = state.timeline.find((entry) => entry.scene === clip.scene);
    toGif(timing.startedAt, timing.endedAt, join(outputDirectory, clip.file));
}
rmSync(frameDirectory, { recursive: true, force: true });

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
