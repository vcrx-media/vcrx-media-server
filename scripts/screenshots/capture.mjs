#!/usr/bin/env node
// Takes the README screenshots from a running VCRX in headless Chrome and writes
// them to docs/screenshots as WebP (no metadata, see scripts/check-private.sh).
// Point it at scripts/screenshots/demo.sh, never at a server with a real library.
//
//   node scripts/screenshots/capture.mjs [base-url]    (default http://127.0.0.1:3790)
//
// With --tour <dir> it records the README's demo GIF instead: frames and an
// ffmpeg concat list in <dir>, from the server scripts/screenshots/gif.sh runs.
//
// CHROME may name the browser binary. Talks to Chrome over --remote-debugging-pipe,
// like scripts/web-smoke.mjs, so it needs nothing beyond Node 20 and Chrome.

import { spawn } from "node:child_process";
import { existsSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const base = (process.argv[2] || "http://127.0.0.1:3790").replace(/\/$/, "");
const tourDir = process.argv[3] === "--tour" ? process.argv[4] : "";
const out = join(dirname(fileURLToPath(import.meta.url)), "..", "..", "docs", "screenshots");
const chrome = process.env.CHROME || [
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
  "/usr/bin/google-chrome", "/usr/bin/google-chrome-stable", "/usr/bin/chromium", "/usr/bin/chromium-browser",
].find((p) => existsSync(p));
if (!chrome) {
  console.error("capture: no Chrome found; set CHROME");
  process.exit(2);
}
const [W, H] = tourDir ? [1200, 750] : [1440, 900];
// The tour's invite link must not show a real address, so the tour uses
// this example name for the demo server.
const tourBase = "http://vcrx.example.com";
const profile = mkdtempSync(join(tmpdir(), "vcrx-shots-"));
const proc = spawn(chrome, ["--headless=new", "--remote-debugging-pipe", `--user-data-dir=${profile}`, "--no-first-run",
  "--hide-scrollbars", `--window-size=${W},${H}`, "--mute-audio",
  // The proxy sends the example name to the demo server; Chrome would otherwise refuse plain http to a public name.
  ...(tourDir ? [`--proxy-server=${new URL(base).host}`, "--disable-features=HttpsUpgrades,HttpsFirstBalancedMode,HttpsFirstBalancedModeAutoEnable",
    "--autoplay-policy=no-user-gesture-required"] : []),
  "about:blank"], { stdio: ["ignore", "ignore", "pipe", "pipe", "pipe"] });
proc.stderr.on("data", () => {});

let nextId = 0;
let buf = "";
const pending = new Map();
proc.stdio[4].on("data", (chunk) => {
  buf += chunk.toString("utf8");
  let i;
  while ((i = buf.indexOf("\0")) >= 0) {
    const msg = JSON.parse(buf.slice(0, i));
    buf = buf.slice(i + 1);
    if (msg.id && pending.has(msg.id)) {
      pending.get(msg.id)(msg);
      pending.delete(msg.id);
    }
  }
});
const send = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
  const id = ++nextId;
  // Chrome never answers a call whose page went away under it.
  const late = setTimeout(() => reject(new Error(`${method}: no answer in 30 s`)), 30000);
  pending.set(id, (m) => {
    clearTimeout(late);
    if (m.error) reject(new Error(`${method}: ${m.error.message}`));
    else resolve(m.result);
  });
  proc.stdio[3].write(JSON.stringify({ id, method, params, sessionId }) + "\0");
});
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// openPage opens a tab, in its own cookie jar when given a browser context.
async function openPage(browserContextId) {
  const { targetId } = await send("Target.createTarget", { url: "about:blank", browserContextId });
  const { sessionId } = await send("Target.attachToTarget", { targetId, flatten: true });
  const s = (m, p) => send(m, p, sessionId);
  await s("Page.enable");
  await s("Emulation.setDeviceMetricsOverride", { width: W, height: H, deviceScaleFactor: 1, mobile: false });
  const evaluate = async (expr) => {
    const r = await s("Runtime.evaluate", { expression: `(async () => { ${expr} })()`, awaitPromise: true, returnByValue: true });
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result.value;
  };
  const open = async (url) => {
    const { errorText } = await s("Page.navigate", { url });
    if (errorText) throw new Error(`${new URL(url).origin}: ${errorText}`);
  };
  return { s, evaluate, open };
}

async function main() {
  const { s, evaluate } = await openPage();
  await s("Page.navigate", { url: `${base}/#/` });
  await sleep(3000);
  const ids = await evaluate(`
    const j = (p) => fetch("/api/v1" + p).then((r) => r.json());
    const lib = (await j("/libraries")).libraries.find((l) => l.kind === "movie");
    const items = (await j("/libraries/" + lib.id + "/items?limit=100")).items;
    const sintel = items.find((i) => i.title === "Sintel");
    return { lib: lib.id, sintel: sintel && sintel.id };`);
  if (!ids.sintel) throw new Error("no Sintel: is this the demo library from scripts/screenshots/demo.sh?");

  const shots = [["home", "#/"], ["library", `#/library/${ids.lib}`], ["details", `#/item/${ids.sintel}`], ["users", "#/settings/users"]];
  mkdirSync(out, { recursive: true });
  for (const [name, route] of shots) {
    await s("Page.navigate", { url: `${base}/${route}` });
    await sleep(3000);
    await evaluate(`await Promise.all([...document.images].map((i) => i.complete ? 0
      : new Promise((r) => { i.onload = i.onerror = r; setTimeout(r, 5000); })));`);
    await sleep(800);
    const { data } = await s("Page.captureScreenshot", { format: "webp", quality: 82 });
    writeFileSync(join(out, `${name}.webp`), Buffer.from(data, "base64"));
    console.log(`capture: ${name}.webp (${route})`);
  }
}

// tour records the owner finding a film, playing it and inviting a friend at
// 1080p, then the friend opening the link in a browser of their own.
async function tour() {
  mkdirSync(tourDir, { recursive: true });
  const frames = [];
  let live = null; // the page being recorded, or null while something loads
  let done = false;
  const recorder = (async () => {
    while (!done) {
      const page = live;
      if (!page) {
        await sleep(20);
        continue;
      }
      const at = Date.now();
      const { data } = await page.s("Page.captureScreenshot", { format: "jpeg", quality: 95 });
      if (live !== page) continue;
      const file = `${String(frames.length).padStart(5, "0")}.jpg`;
      writeFileSync(join(tourDir, file), Buffer.from(data, "base64"));
      frames.push({ file, at, end: Date.now() });
      await sleep(Math.max(0, 80 - (Date.now() - at)));
    }
  })();
  recorder.catch(() => {}); // awaited below; a failed step must be reported first

  // A caption and a pointer, drawn over the app and gone with the page.
  const caption = (page, text) => page.evaluate(`
    let el = document.getElementById("tour-caption");
    if (!el) {
      el = document.createElement("div");
      el.id = "tour-caption";
      el.style.cssText = "position:fixed;left:50%;bottom:34px;transform:translateX(-50%);z-index:99999;padding:13px 26px;border-radius:999px;"
        + "background:#008f11;color:#fff;font:600 25px Inter,sans-serif;white-space:nowrap;box-shadow:0 6px 30px rgba(0,0,0,.7);pointer-events:none";
      document.documentElement.append(el);
    }
    el.textContent = ${JSON.stringify(text)};`);
  const find = `const find = (sel, text) => [...document.querySelectorAll(sel)].find((e) => e.offsetParent && (!text || e.textContent.includes(text)));`;
  const waitFor = async (page, sel, text = "") => {
    for (let t = 0; t < 100; t++) {
      if (await page.evaluate(`${find} return !!find(${JSON.stringify(sel)}, ${JSON.stringify(text)});`)) return;
      await sleep(100);
    }
    throw new Error(`the tour never saw ${sel} ${text}`);
  };
  const click = async (page, sel, text = "") => {
    await waitFor(page, sel, text);
    const p = await page.evaluate(`${find}
      const el = find(${JSON.stringify(sel)}, ${JSON.stringify(text)});
      el.scrollIntoView({ block: "nearest" });
      const r = el.getBoundingClientRect();
      const [x, y] = [r.x + r.width / 2, r.y + r.height / 2];
      let c = document.getElementById("tour-pointer");
      if (!c) {
        c = document.createElement("div");
        c.id = "tour-pointer";
        c.style.cssText = "position:fixed;left:600px;top:420px;width:26px;height:26px;margin:-13px;border-radius:50%;z-index:99999;"
          + "background:rgba(255,255,255,.85);box-shadow:0 0 0 3px #008f11,0 2px 12px #000;transition:left .45s,top .45s,transform .12s;pointer-events:none";
        document.documentElement.append(c);
        c.getBoundingClientRect();
      }
      c.style.left = x + "px";
      c.style.top = y + "px";
      await new Promise((r) => setTimeout(r, 550));
      c.style.transform = "scale(.7)";
      await new Promise((r) => setTimeout(r, 130));
      c.style.transform = "";
      return { x, y };`);
    for (const type of ["mousePressed", "mouseReleased"]) await page.s("Input.dispatchMouseEvent", { type, ...p, button: "left", clickCount: 1 });
  };
  const images = (page) => page.evaluate(`await Promise.all([...document.images].map((i) => i.complete ? 0
    : new Promise((r) => { i.onload = i.onerror = r; setTimeout(r, 3000); })));`);

  const owner = await openPage();
  await owner.open(`${tourBase}/#/login`);
  await sleep(1500);
  await owner.evaluate(`
    const { api, device } = await import("/js/api.js");
    await api("/auth/login", { method: "POST",
      body: { username: "admin", password: ${JSON.stringify(process.env.VCRX_DEMO_PASSWORD || "")}, device: device(), cookie: true } });
    const libs = await api("/libraries");
    setTimeout(() => { location.hash = "#/library/" + libs.libraries[0].id; location.reload(); }, 50);`);
  await sleep(2500);
  await waitFor(owner, "a", "Sintel");
  await images(owner);
  await caption(owner, "Your movies, on your own server");
  live = owner;
  await sleep(2000);
  await click(owner, "a", "Sintel");
  await waitFor(owner, "select[aria-label=Version]");
  await caption(owner, "One film, two copies: 4K and 1080p");
  await sleep(1300);
  // Headless Chrome does not draw an open menu, so step through its choices.
  for (const i of [1, 0]) {
    await owner.evaluate(`document.querySelector("select[aria-label=Version]").selectedIndex = ${i};`);
    await sleep(1100);
  }
  await click(owner, "button.btn-primary", "Play");
  await waitFor(owner, ".player video");
  await caption(owner, "Press play");
  await sleep(3000);

  live = null;
  await owner.open(`${tourBase}/#/settings/devices`);
  await waitFor(owner, ".scope-form input[name=name]");
  await sleep(600);
  await caption(owner, "Invite a friend, up to 1080p");
  live = owner;
  await sleep(500);
  await click(owner, ".scope-form input[name=name]");
  for (const ch of "Mark's laptop") {
    await owner.s("Input.insertText", { text: ch });
    await sleep(55);
  }
  await sleep(900);
  await click(owner, ".scope-form button[type=submit]");
  await waitFor(owner, ".invite-card .qr");
  await owner.evaluate(`document.querySelector(".invite-card").scrollIntoView({ block: "center" });`);
  await caption(owner, "Send the link. No account needed.");
  await sleep(2600);
  const link = await owner.evaluate(`return document.querySelector(".invite-link").value;`);
  if (!link.startsWith(`${tourBase}/`)) throw new Error("the invite link shows another address");

  const { browserContextId } = await send("Target.createBrowserContext");
  const friend = await openPage(browserContextId);
  await friend.open(link);
  await waitFor(friend, "button", "Join");
  await sleep(500);
  await caption(friend, "Your friend opens it");
  live = friend;
  await sleep(1300);
  await click(friend, "button", "Join");
  await waitFor(friend, "a", "Sintel");
  await sleep(1200);
  await click(friend, "a", "Sintel");
  await waitFor(friend, "button.btn-primary", "Play");
  // The point of the demo, so check it and do not only film it.
  const seen = await friend.evaluate(`const id = location.hash.split("/").pop();
    return (await (await fetch("/api/v1/items/" + id)).json()).versions.map((v) => v.resolution);`);
  if (seen.join() !== "1080p") throw new Error(`the friend sees ${seen}, not only 1080p`);
  await caption(friend, "They get the 1080p copy. Never the 4K one.");
  await sleep(3400);
  live = null;
  done = true;
  await recorder;

  // Each frame lasts until the next; a cut while a page loaded is not kept.
  const list = frames.map((f, i) => {
    const next = frames[i + 1];
    const ms = next ? Math.min(next.at - f.at, Math.max(300, f.end - f.at)) : 400;
    return `file '${f.file}'\nduration ${(ms / 1000).toFixed(3)}`;
  });
  writeFileSync(join(tourDir, "frames.txt"), `${list.join("\n")}\nfile '${frames.at(-1).file}'\n`);
  console.log(`capture: ${frames.length} frames`);
}

let code = 0;
try {
  await (tourDir ? tour() : main());
} catch (e) {
  console.error(`capture: ${e.message}`);
  code = 1;
}
// Chrome keeps writing its profile for a moment after the signal.
await new Promise((r) => { proc.once("exit", r); proc.kill(); setTimeout(r, 3000); });
try {
  rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
} catch {
  // A leftover profile in the temp dir is harmless.
}
process.exit(code);
