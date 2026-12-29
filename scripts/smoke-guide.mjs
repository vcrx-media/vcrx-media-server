// The IPTV guide's part of web-smoke.mjs: its rules (static/js/guide.js) with
// the cases of the TV app's GuideTest.kt, then the page with an invented
// provider that this file serves, then the night the clocks go forward.

import { createServer } from "node:http";

const SLOT = 30 * 60000;
const HOUR = 2 * SLOT;
const CHANNELS = 90;

// The rules, run in the page with the clock of London. Returns what is wrong.
const RULES = `
  const g = await import("/js/guide.js");
  const bad = [];
  const same = (what, got, want) => {
    if (JSON.stringify(got) !== JSON.stringify(want)) bad.push(what + ": " + JSON.stringify(got) + ", not " + JSON.stringify(want));
  };
  const t = (text) => new Date(text).getTime();
  const p = (title, start, stop) => ({ title, start: t("2027-05-" + start), stop: t("2027-05-" + stop) });
  const clock = (ms) => new Date(ms).toTimeString().slice(0, 5);
  const show = (list) => list.map((b) => clock(b.start) + "-" + clock(b.stop) + " " + (b.program ? b.program.title : b.kind));
  const now = t("2027-05-10T20:10");
  const data = [
    [p("Early Film", "10T19:00", "10T21:00"), p("Quiz", "10T21:00", "10T21:30"), p("Late News", "10T21:30", "10T22:30"), p("Night Film", "10T22:30", "11T01:00")],
    [p("Bulletin", "10T20:00", "10T20:30"), p("Cookery", "10T22:00", "10T23:00")],
    [],
  ];
  const line = (row, from, to) => g.blocks(data[row], from, to);
  const press = (c, ...keys) => keys.reduce((at, k) => g.move(at, k, 3, 2, now, line), c);
  const on = (c) => { const b = g.focused(c, now, line); return clock(c.at) + " " + (b.program ? b.program.title : b.kind); };
  const start = { row: 0, at: now };

  same("a programme from before the window", show(line(0, t("2027-05-10T20:00"), t("2027-05-10T22:00"))), ["20:00-21:00 Early Film", "21:00-21:30 Quiz", "21:30-22:00 Late News"]);
  same("overlaps, doubles, gaps and no length", show(g.blocks([p("Second", "10T21:00", "10T22:00"), p("First", "10T20:00", "10T21:15"), p("First again", "10T20:00", "10T20:45"),
    p("Nothing", "10T22:00", "10T22:00"), p("After", "10T23:00", "10T23:30")], t("2027-05-10T20:00"), t("2027-05-11T00:00"))),
    ["20:00-21:00 First", "21:00-22:00 Second", "22:00-23:00 gap", "23:00-23:30 After", "23:30-00:00 gap"]);
  same("right", on(press(start, "right", "right")), "21:30 Late News");
  same("down keeps the time", on(press(start, "right", "right", "down")), "21:30 gap");
  same("left stops at now", press(start, "right", "left", "left"), start);
  same("a gap goes by half hours", ["right", "right", "right", "right", "right", "left", "left"].map(((c) => (k) => on(c = press(c, k)))({ row: 1, at: now })),
    ["20:30 gap", "21:00 gap", "21:30 gap", "22:00 Cookery", "23:00 gap", "22:00 Cookery", "21:30 gap"]);
  same("up from the first channel", press(start, "up"), null);
  same("a screen of channels", [press(start, "pagedown").row, press(start, "pagedown", "pagedown").row, press(start, "pagedown", "pageup").row], [2, 2, 0]);
  same("the guide's end", press(start, ...Array(20).fill("dayforward")).at, now + g.AHEAD);
  const act = (c) => g.action(g.focused(c, now, line), now);
  same("choosing", [act(start), act(press(start, "right")), act({ row: 2, at: now }), act(press(start, "down", "right")), g.action({ kind: "failed", start: now }, now),
    ...["programme", "gap"].map((kind) => g.action({ kind, start: now - 2, stop: now - 1, program: kind === "gap" ? undefined : { start: now - 2 } }, now))],
    ["watch", "details", "watch", "none", "retry", "details", "none"]);
  same("the lit half hour", g.lit({ start: now, stop: t("2027-05-10T23:00"), kind: "gap" }, now).map(clock), ["20:10", "20:30"]);

  // The clocks: 01:00 to 02:00 is missing on 28 March 2027 and comes twice on 31 October.
  const ticks = (from) => [0, 1, 2, 3, 4].map((i) => clock(from + i * g.SLOT));
  same("spring", ticks(g.slot(t("2027-03-28T00:10"))), ["00:00", "00:30", "02:00", "02:30", "03:00"]);
  same("autumn", ticks(g.slot(t("2027-10-31T00:40"))), ["00:30", "01:00", "01:30", "01:00", "01:30"]);
  const autumn = t("2027-10-31T00:30");
  same("a programme over the change keeps its length", g.blocks([{ title: "Overnight", start: autumn, stop: autumn + 6 * g.SLOT }], autumn, autumn + 5 * g.SLOT)
    .map((b) => (b.stop - b.start) / g.SLOT), [5]);
  const eve = t("2027-03-27T20:00");
  same("a day on over the change", (g.shiftDay(eve, 1) - eve) / 3600000, 23);

  const ids = Array.from({ length: 300 }, (_, i) => i + 1);
  const view = t("2027-05-10T20:00"), span = 5 * g.SLOT;
  const cache = new g.GuideCache();
  const first = cache.wanted(ids, 0, 6, view, span, now);
  same("the first read", first.map((r) => [r.channels[0], r.channels.length]), [[1, 20]]);
  same("a read further down", cache.wanted(ids, 150, 6, view, span, now).map((r) => [r.channels[0], r.channels.length]), [[141, 20], [161, 20]]);
  cache.begin(first[0]);
  same("not asked twice", cache.wanted(ids, 0, 6, view, span, now), []);
  same("loading", cache.line(1, view, view + span).map((b) => b.kind), ["loading"]);
  cache.failed(first[0], now);
  same("failed", [cache.line(1, view, view + span)[0].kind, cache.anyFailed(ids, view, view + span), cache.wanted(ids, 0, 6, view, span, now + g.RETRY - 1).length,
    cache.wanted(ids, 0, 6, view, span, now + g.RETRY).length], ["failed", true, 0, 1]);
  cache.loaded(first[0], new Map([[1, data[0]]]), now);
  same("loaded", [cache.line(1, view, view + span)[0].program.title, cache.line(2, view, view + span)[0].kind, cache.wanted(ids, 0, 6, view, span, now + g.STALE - 1).length,
    cache.wanted(ids, 0, 6, view, span, now + g.STALE).length], ["Early Film", "gap", 0, 1]);
  const small = new g.GuideCache(40);
  for (const from of [1, 21, 41]) small.loaded({ channels: ids.slice(from - 1, from + 19), from: g.chunkOf(view) }, new Map(), now);
  same("the cache stays small", [small.entries.size, small.line(1, view, view + span)[0].kind, small.line(60, view, view + span)[0].kind], [40, "loading", "gap"]);

  const ch = (id, number, group) => ({ id, number, group });
  same("groups", g.groupsOf([ch(1, "300", "Movies"), ch(2, "4.1", "Local"), ch(9, null, "Later"), ch(5, null, "Sooner"), ch(6, "7", null)], [2, 77], [6, 1, 6]).map((x) => x.title + " " + x.channels.map((c) => c.id)),
    ["All channels 1,2,9,5,6", "Favorites 2", "Recently Watched 6,1", "Local 2", "Movies 1", "Sooner 5", "Later 9", "Other channels 6"]);
  return bad;`;

// serveProvider is an invented playlist and guide on loopback. Channel n starts
// "Evening Film n" an hour before the current half hour (every ninth channel
// has no guide), then "Short n" and "Long n" follow by turns for two days.
async function serveProvider() {
  const slot = Math.floor(Date.now() / SLOT) * SLOT;
  const stamp = (ms) => new Date(ms).toISOString().replace(/[-:T]/g, "").slice(0, 14) + " +0000";
  let list = "#EXTM3U\n";
  let guide = '<?xml version="1.0"?><tv>';
  for (let n = 1; n <= CHANNELS; n++) {
    list += `#EXTINF:-1 tvg-id="g${n}" tvg-chno="${100 + n}" group-title="${n % 2 ? "Odd" : "Even"}",Sample ${n}\nhttp://127.0.0.1:9/${n}.ts\n`;
    if (n % 9 === 0) continue;
    const add = (title, from, to) => {
      guide += `<programme channel="g${n}" start="${stamp(from)}" stop="${stamp(to)}"><title>${title} ${n}</title><desc>Invented.</desc></programme>`;
    };
    add("Evening Film", slot - HOUR, slot + HOUR);
    for (let at = slot + HOUR; at < slot + 48 * HOUR; at += 3 * SLOT) {
      add("Short", at, at + SLOT);
      add("Long", at + SLOT, at + 3 * SLOT);
    }
  }
  const server = createServer((req, res) => res.end(req.url === "/guide.xml" ? guide + "</tv>" : list));
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  return { server, url: `http://127.0.0.1:${server.address().port}` };
}

export async function guideChecks({ s, base, evaluate, press, fail, net, onEvent, album, exceptions }) {
  console.log("guide: the rules, the page, the night the clocks change");
  const bad = (what) => fail("guide", what);
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  await s("Emulation.setTimezoneOverride", { timezoneId: "Europe/London" });
  for (const b of await evaluate(RULES)) bad(b);
  // Kathmandu is 5 h 45 min ahead: its half hours are not the world's.
  await s("Emulation.setTimezoneOverride", { timezoneId: "Asia/Kathmandu" });
  const odd = await evaluate(`return new Date((await import("/js/guide.js")).slot(new Date("2027-05-10T20:40").getTime())).toTimeString().slice(0, 5);`);
  if (odd !== "20:30") bad(`the half hour of 20:40 in Kathmandu is ${odd}`);
  await s("Emulation.setTimezoneOverride", { timezoneId: "" });

  const { server, url } = await serveProvider();
  const api = (method, path, body) => evaluate(`const { api } = await import("/js/api.js");
    return api(${JSON.stringify(path)}, { method: ${JSON.stringify(method)}, body: ${JSON.stringify(body)} });`);
  let source = null;
  try {
    source = await api("POST", "/admin/live/sources", { name: "Smoke guide", playlist: `${url}/list.m3u`, guide: `${url}/guide.xml` });
    if (source.last_error || source.guide_error) return bad(`the provider was not read: ${source.last_error || source.guide_error}`);
    // Between 23:00 and midnight, whenever this runs: the next programmes are tomorrow's.
    const ahead = 23 - new Date().getUTCHours();
    await s("Emulation.setTimezoneOverride", { timezoneId: `Etc/GMT${ahead > 14 ? `+${24 - ahead}` : -ahead}` });
    await page();
    await stars();
    await clocks();
  } finally {
    await s("Emulation.setTimezoneOverride", { timezoneId: "" });
    await s("Page.navigate", { url: "about:blank" }); // a new document, with its own clock
    await s("Page.navigate", { url: `${base}/#/live` });
    const off = Math.abs(await evaluate("return Date.now();") - Date.now());
    if (off > 60000) bad(`the checks after the guide run ${off} ms off the clock`);
    if (source) await api("DELETE", `/admin/live/sources/${source.id}`);
    server.close();
  }

  async function page() {
    const reads = [];
    onEvent((m) => {
      if (m.method === "Network.requestWillBeSent" && m.params.request.url.includes("/live/guide?")) reads.push(new URL(m.params.request.url).searchParams.get("channels").split(",").length);
    });
    await s("Network.enable");
    const wait = (cond) => `for (let i = 0; i < 60 && !(${cond}); i++) await new Promise((r) => setTimeout(r, 100));`;
    const grid = `document.querySelector(".guide-grid")`;
    const ready = wait(`${grid} && document.querySelector(".guide-cell.programme")`);
    const state = async (code = "") => {
      await sleep(150);
      return evaluate(`${code}
        const at = document.getElementById(${grid}?.getAttribute("aria-activedescendant"));
        const dialog = document.querySelector("dialog[open]");
        return { hash: location.hash, about: document.querySelector(".guide-info")?.innerText || "", at: at ? at.getAttribute("aria-label") : "", focus: document.activeElement === ${grid},
          group: document.querySelector(".live-group[aria-checked=true]")?.textContent, day: document.querySelector(".guide-corner")?.textContent, dialog: dialog ? dialog.innerText : "", rows: document.querySelectorAll(".guide-row").length,
          names: [...document.querySelectorAll(".guide-row")].map((r) => [parseFloat(r.style.top), r.querySelector(".guide-name").textContent]).sort((a, b) => a[0] - b[0]).map((r) => r[1]),
          left: ${grid}?.scrollLeft, top: ${grid}?.scrollTop, note: document.querySelector(".guide-failed")?.textContent };`);
    };
    const key = async (name, times = 1, shift = false) => {
      for (let i = 0; i < times; i++) await press(name, name === " " ? "Space" : name, { Enter: 13, Escape: 27, Home: 36, ArrowLeft: 37, ArrowUp: 38, ArrowRight: 39, ArrowDown: 40, PageUp: 33, PageDown: 34 }[name], name === "Enter" ? "\r" : undefined, shift ? 8 : 0);
    };
    const expect = (what, ok, got) => { if (!ok) bad(`${what}: ${JSON.stringify(got).slice(0, 400)}`); };

    // From the IPTV page, on what is on now, with only the near channels read and drawn.
    await s("Page.navigate", { url: `${base}/#/live` });
    let now = await state(`${wait(`document.querySelector('.toolbar a[href="#/live/guide"]')`)}
      document.querySelector('.toolbar a[href="#/live/guide"]').click(); ${ready}`);
    expect("opens on what is on now with the keyboard in the grid", now.focus && now.at.startsWith("Evening Film 1,") && now.left === 0, now);
    expect("draws only the rows near the screen", now.rows > 5 && now.rows < 30, now.rows);
    expect("reads only the channels near the screen", reads.length <= 4 && reads.every((n) => n <= 20), reads);
    // The now line stops at a title: the title lies over it, on its block's own colour.
    const line = await evaluate(`const z = (e) => Number(getComputedStyle(e).zIndex), fill = (e) => getComputedStyle(e).backgroundColor;
      return [...document.querySelectorAll(".guide-cell span")].filter((t) => z(t) <= z(document.querySelector(".guide-now")) || fill(t) !== fill(t.parentElement) || fill(t) === "rgba(0, 0, 0, 0)").length;`);
    expect("no title is crossed by the now line", line === 0, line);
    const early = await evaluate(`return document.querySelector(".guide-cell.programme").classList.contains("early");`);
    expect("marks a programme that began before the window", early, early);

    await key("ArrowRight");
    now = await state();
    expect("Right goes to the next programme", now.at.startsWith("Short 1,") && now.about.includes("Short 1"), now);
    await key("Enter");
    now = await state();
    expect("Enter on a later programme shows its details", now.dialog.includes("Short 1") && now.hash === "#/live/guide", now);
    await key("Escape");
    now = await state();
    expect("Escape closes the details and stays", !now.dialog && now.focus && now.hash === "#/live/guide", now);
    await key("ArrowDown", 40);
    now = await state(wait(`document.querySelector(".guide-info").innerText.includes("Short 41")`));
    expect("Down scrolls and reads on", now.at.startsWith("Short 41,") && now.top > 0 && now.rows < 30, now);
    await key("Home");
    await key("ArrowRight", 1, true);
    now = await state(wait(`document.querySelector(".guide-corner").textContent === "Tomorrow"`));
    expect("Shift and Right goes a day on", now.day === "Tomorrow" && now.left > 0, now);
    await key("Home");
    now = await state();
    expect("Home goes back to now", now.at.startsWith("Evening Film 41,") && now.left === 0, now);

    // Sideways in small steps from now, by wheel and by keys: a cell over every
    // half hour in sight, with its time above it, and none that stays unread.
    const whole = () => evaluate(`const g = ${grid}, px = (n) => parseFloat(getComputedStyle(g).getPropertyValue(n));
      const col = px("--guide-col"), slot = px("--guide-slot"), from = g.scrollLeft + col, to = g.scrollLeft + g.clientWidth;
      const box = g.getBoundingClientRect(), inSight = (e) => { const b = e.getBoundingClientRect(); return b.top < box.bottom && b.bottom > box.top + px("--guide-head"); };
      const place = (e) => [parseFloat(e.style.left), parseFloat(e.style.left) + parseFloat(e.style.width)];
      await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
      const bad = [];
      for (const row of [...document.querySelectorAll(".guide-row")].filter(inSight)) {
        let at = from;
        for (const [a, b] of [...row.querySelectorAll(".guide-cell")].map(place).sort((p, q) => p[0] - q[0])) if (a <= at + 1) at = Math.max(at, b);
        if (at < to - 1) bad.push(row.querySelector(".guide-name").textContent + " is blank");
      }
      const ticks = [...document.querySelectorAll(".guide-ticks span")].map((e) => Math.round(parseFloat(e.style.left)));
      for (let x = col + Math.ceil(g.scrollLeft / slot) * slot; x < to - 1; x += slot) if (!ticks.includes(Math.round(x))) bad.push("no time at " + x);
      const unread = () => [...document.querySelectorAll(".guide-cell.loading")].filter((e) => inSight(e) && place(e)[0] < to && place(e)[1] > from).length;
      ${wait("!unread()")}
      if (unread()) bad.push(unread() + " unread");
      return { left: g.scrollLeft, bad: bad.slice(0, 3) };`);
    const middle = await evaluate(`const b = ${grid}.getBoundingClientRect(); return { x: b.left + b.width / 2, y: b.top + b.height / 2 };`);
    for (const how of ["wheel", "keys"]) {
      let step = null;
      for (let i = 0; i < (how === "wheel" ? 36 : 20) && !step?.bad.length; i++) {
        if (how === "wheel") await s("Input.dispatchMouseEvent", { type: "mouseWheel", ...middle, deltaX: 90, deltaY: 0 });
        else await key("ArrowRight");
        await sleep(60);
        step = await whole();
      }
      expect(`no hole in the guide, sideways by ${how}`, step.left > 2000 && !step.bad.length, step);
      await key("Home");
      await sleep(200);
    }

    // Watching a channel, and back to the same place. Nothing answers the
    // stream, so the player says so; the way back is what counts here.
    await key("Enter");
    now = await state(wait(`location.hash.startsWith("#/live/") && document.querySelector(".error-box")`));
    expect("Enter on what is on now opens the channel", /^#\/live\/\d+\?guide=all$/.test(now.hash), now);
    now = await state(`history.back(); ${ready} ${wait(`document.querySelector(".guide-info").innerText.includes("Evening Film")`)}`);
    expect("Back returns to the same channel", now.at.startsWith("Evening Film 41,") && now.focus, now);

    await key("Enter");
    const back = await evaluate(`${wait(`document.querySelector(".error-box")`)} return document.querySelector(".player .top a, .player a.btn").getAttribute("href");`);
    await key("Escape");
    now = await state(`${ready} ${wait(`document.querySelector(".guide-info")?.innerText.includes("Evening Film")`)}`);
    expect("the player's Back and Escape return to the same channel", now.at.startsWith("Evening Film 41,") && back === now.hash, { back, now });

    now = await state(`history.back(); ${wait(`location.hash === "#/live"`)}`);
    expect("Back from the guide leaves it, and does not play the channel again", now.hash === "#/live", now.hash);
    await state(`history.forward(); ${ready}`);

    // Another channel from the player, outside the group the guide is on.
    await evaluate(`[...document.querySelectorAll(".live-group")].find((b) => b.textContent === "Odd").click(); ${grid}.focus();`);
    await key("Home");
    await key("Enter");
    await evaluate(wait(`document.querySelector(".player .error-box")`));
    const was = await evaluate("return location.hash;");
    await key("ArrowDown");
    await evaluate(`${wait(`location.hash !== ${JSON.stringify(was)} && document.querySelector(".player .error-box")`)}`);
    const watched = await evaluate(`return document.querySelector(".ptitle").textContent.trim().split(/ +/).slice(0, 3).join(" ");`);
    await key("Escape");
    now = await state(`${ready}`);
    expect("the guide opens on the channel that was changed to", watched !== "" && now.about.replace(/ +/g, " ").startsWith(watched), { watched, about: now.about });
    now = await state(`history.back(); ${wait(`location.hash === "#/live"`)}`);
    expect("Back leaves the guide after a change of channel too", now.hash === "#/live", now.hash);
    await freshGuide();
    await evaluate(ready);

    // The end, 14 days on: the grid grows no wider, and nothing after it is read.
    const end = await evaluate(`const g = ${grid}, wide = g.scrollWidth;
      const asked = [], real = window.fetch;
      window.fetch = (u, o) => { const q = new URL(u, location.href); if (q.pathname.endsWith("/live/guide")) asked.push(Number(q.searchParams.get("from"))); return real(u, o); };
      for (let i = 0; i < 4; i++) { g.scrollLeft = 1e9; await new Promise((r) => setTimeout(r, 400)); }
      window.fetch = real;
      return { wide, now: g.scrollWidth, late: asked.filter((t) => t > Date.now() + 14 * 24 * ${HOUR} + ${SLOT}).length, asked: asked.length };`);
    expect("the guide ends after 14 days", end.now === end.wide && end.late === 0 && end.asked > 0, end);

    // Another size, as when a phone is turned: the times stay over their programmes, and what comes into sight is read.
    const size = async (width, height) => {
      await s("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: 1, mobile: false });
      await sleep(900);
      return evaluate(`
        const g = ${grid}, box = g.getBoundingClientRect();
        // In sight only: what is drawn ready beyond the right edge may wait for its own read, at some hours of the day.
        const loading = () => [...document.querySelectorAll(".guide-cell.loading")].filter((e) => { const c = e.getBoundingClientRect(); return c.left < box.right && c.top < box.bottom; }).length;
        ${wait("loading() === 0")}
        const ticks = [...document.querySelectorAll(".guide-ticks span")].map((e) => parseFloat(e.style.left));
        const px = (n) => parseFloat(getComputedStyle(g).getPropertyValue(n));
        return { ticks: ticks.slice(0, 2), want: [px("--guide-col"), px("--guide-col") + px("--guide-slot")], loading: loading() };`);
    };
    await s("Emulation.setDeviceMetricsOverride", { width: 700, height: 500, deviceScaleFactor: 1, mobile: false });
    await freshGuide();
    await evaluate(ready);
    await sleep(600);
    const tall = await size(1800, 3000), narrow = await size(700, 500);
    expect("the times stay over their programmes at another size", [tall, narrow].every((t) => String(t.ticks) === String(t.want)), { tall, narrow });
    expect("what a larger window shows is read", tall.loading === 0, tall);
    await s("Emulation.clearDeviceMetricsOverride");
    await freshGuide();
    await evaluate(ready);

    // The groups.
    await key("Home");
    await key("PageUp", 12);
    await key("ArrowUp");
    await key("ArrowRight", 2);
    now = await state();
    const groups = await evaluate(`return [...document.querySelectorAll(".live-group")].map((b) => b.textContent);`);
    expect("lists the groups", JSON.stringify(groups.filter((t) => t !== "Recently Watched")) === '["All channels","Odd","Even"]', groups);
    expect("Up reaches the groups, Right changes them", now.group === groups[2] && !now.focus, now);
    await evaluate(`[...document.querySelectorAll(".live-group")].find((b) => b.textContent === "Even").click();`);
    await key("ArrowDown");
    now = await state();
    expect("Down goes back to the grid, on that group", now.focus && now.names.length > 5 && now.names.every((t) => Number(t.split(" ")[1]) % 2 === 0), now);

    // A guide that does not answer, and one that does again.
    await net.intercept("*/live/guide?*", "Request", (p) => net.fulfill(p, 500, { error: "internal", message: "Not now." }));
    await freshGuide();
    now = await state(wait(`document.querySelector(".guide-cell.failed")`));
    expect("says that the guide did not load", now.note.includes("did not load") && now.at.startsWith("Could not load"), now);
    await net.stopIntercepting();
    await key("Enter");
    now = await state(ready);
    expect("Enter tries again", now.at.startsWith("Evening Film 1,") && !now.note, now);

    // Music under the guide: the last channel, stays above the player bar.
    if (!album) bad("no album to play under the guide (run against scripts/dev-server.sh)");
    for (const [name, width, height, mobile] of album ? [["a desktop", 1280, 800, false], ["a phone", 390, 844, true]] : []) {
      await s("Emulation.setDeviceMetricsOverride", { width, height, deviceScaleFactor: 1, mobile });
      await s("Page.navigate", { url: "about:blank" });
      await s("Page.navigate", { url: `${base}/#/music/album/${album}` });
      const bar = `document.getElementById("music-bar")`;
      await evaluate(`${wait(`document.querySelector(".music-head .btn-primary")`)} document.querySelector(".music-head .btn-primary").click();
        ${wait(`${bar} && !${bar}.hidden`)} location.hash = "#/live/guide"; ${ready}`);
      await key("PageDown", 30);
      const last = await evaluate(`${wait(`document.getElementById(${grid}.getAttribute("aria-activedescendant"))?.getAttribute("aria-label") === "No guide"`)}
        const at = document.getElementById(${grid}.getAttribute("aria-activedescendant")), top = ${bar}.getBoundingClientRect().top;
        return { at: at?.getAttribute("aria-label"), about: document.querySelector(".guide-info").innerText, bar: !${bar}.hidden, row: at?.getBoundingClientRect().bottom - top, box: ${grid}.getBoundingClientRect().bottom - top };`);
      expect(`the last channel stays above the music bar on ${name}`, last.bar && last.at && last.about.includes(`Sample ${CHANNELS}`) && last.row <= 0 && last.box <= 0, last);
      await evaluate(`${bar}.querySelector('[aria-label="Stop and clear the queue"]')?.click();`);
    }

    // An answer that breaks off is a read that failed too.
    await net.intercept("*/live/guide?*", "Request", (p) => s("Fetch.fulfillRequest", { requestId: p.requestId, responseCode: 200,
      responseHeaders: [{ name: "Content-Type", value: "application/json" }], body: Buffer.from('{"channels":[').toString("base64") }));
    await freshGuide();
    now = await state(wait(`document.querySelector(".guide-cell.failed")`));
    expect("says so when an answer breaks off", now.note.includes("did not load") && now.at.startsWith("Could not load"), now);
    await net.stopIntercepting();

    // The clock at the press counts, not the page's of up to half a minute ago:
    // here Evening Film has ended and Short is on since the page was drawn.
    const later = `const real = Date.now.bind(Date), on = Math.floor(real() / ${SLOT}) * ${SLOT} + ${HOUR + 60000} - real(); Date.now = () => real() + on;`;
    await freshGuide();
    await evaluate(ready);
    await key("ArrowRight");
    await evaluate(later);
    await key("Enter");
    now = await state();
    expect("Enter on a programme that has begun plays it", /^#\/live\/\d+\?guide=/.test(now.hash) && !now.dialog, now);
    await freshGuide();
    await evaluate(`${ready} ${later} document.querySelector(".guide-cell.programme").click();`);
    now = await state();
    expect("a click on one that has ended shows its details", now.dialog.includes("Evening Film 1") && now.hash.startsWith("#/live/guide"), now);

    // A phone: nothing wider than the screen, and a tap shows the details.
    await s("Emulation.setDeviceMetricsOverride", { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
    await freshGuide();
    const phone = await evaluate(`${ready}
      const cells = [...document.querySelectorAll(".guide-cell.programme")].filter((c) => c.textContent.startsWith("Short"));
      ${grid}.scrollLeft = 200;
      cells[0].click();
      const box = ${grid}.getBoundingClientRect();
      return { wide: document.documentElement.scrollWidth, tall: box.height, below: box.bottom - document.getElementById("tabbar").getBoundingClientRect().top,
        dialog: document.querySelector("dialog[open]")?.innerText || "" };`);
    expect("fits a phone", phone.wide <= 390 && phone.tall > 400 && phone.below <= 0 && phone.dialog.includes("Short"), phone);
    await s("Emulation.clearDeviceMetricsOverride");
    await evaluate(`document.querySelector("dialog[open]")?.close(); ${grid}.focus();`);
    await key("Escape");
    now = await state(wait(`location.hash === "#/live"`));
    expect("Escape leaves", now.hash === "#/live", now.hash);
    if (exceptions().length) bad(`threw: ${exceptions()[0]}`);
  }

  // Favorites: the star and the groups on the IPTV page and in the guide, by
  // keyboard and on a phone, a server that is slow or refuses, and a kid's own list.
  async function stars() {
    const expect = (what, ok, got) => { if (!ok) bad(`${what}: ${JSON.stringify(got).slice(0, 400)}`); };
    const until = (cond) => `for (let i = 0; i < 60 && !(${cond}); i++) await sleep(100);`;
    // What the page shows, once cond holds or six seconds have passed.
    const look = (cond = "true") => evaluate(`const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
      const star = (n) => document.querySelector('.live-star[aria-label="Sample ' + n + ' in Favorites"]');
      const on = (n) => star(n)?.getAttribute("aria-pressed");
      const lines = () => [...document.querySelectorAll(".live-row .live-name, .guide-name")].map((e) => e.textContent);
      const group = () => document.querySelector(".live-group[aria-checked=true]")?.textContent;
      const groups = () => [...document.querySelectorAll(".live-group")].map((b) => b.textContent).filter((t) => t !== "Recently Watched").join();
      ${until(cond)}
      return { lines: lines().length, first: lines()[0], group: group(), groups: groups(), one: on(1), two: on(2), three: on(3), hash: location.hash,
        focus: document.activeElement.getAttribute("aria-label") || document.activeElement.textContent, toast: document.getElementById("toast").textContent };`);
    const open = async (path, cond) => {
      await s("Page.navigate", { url: "about:blank" });
      await s("Page.navigate", { url: `${base}/#${path}` });
      return look(cond);
    };
    const click = (sel) => evaluate(`const e = ${sel}; e.focus(); e.click();`);
    const star = (n) => `document.querySelector('.live-star[aria-label="Sample ${n} in Favorites"]')`;
    const tab = (name) => `[...document.querySelectorAll(".live-group")].find((b) => b.textContent === "${name}")`;
    const mine = async () => (await api("GET", "/live/favourites")).channels.map((c) => c.name).join();

    let now = await open("/live", `lines().length === ${CHANNELS} && star(1)`);
    expect("the IPTV page lists every channel, with its groups and empty stars", now.lines === CHANNELS && now.one === "false" && now.group === "All channels" && now.groups === "All channels,Odd,Even", now);
    // Evening Film is on from an hour before this half hour to an hour after it.
    const bar = await evaluate(`const b = document.querySelector(".live-bar"); return b.firstChild.offsetWidth / b.offsetWidth;`);
    expect("the bar shows how far in the programme is", bar > 0.4 && bar < 0.8, bar);
    await click(star(1));
    await click(star(2));
    await press("Enter", "Enter", 13, "\r"); // off again, by keyboard
    now = await look(`on(2) === "false"`);
    expect("a star adds a channel, and takes it off by keyboard", now.one === "true" && now.two === "false" && now.focus === "Sample 2 in Favorites" && now.groups === "All channels,Favorites,Odd,Even", now);
    await click(star(3));
    await look(`on(3) === "true"`);
    await sleep(300);
    expect("the server has the list", await mine() === "Sample 1,Sample 3", await mine());

    // The groups filter the list, and the way back from a channel keeps the group.
    await click(tab("All channels"));
    await press("ArrowRight", "ArrowRight", 39);
    now = await look(`group() !== "All channels"`);
    if (now.group === "Recently Watched") { await press("ArrowLeft", "ArrowLeft", 37); now = await look(); }
    expect("Right goes to Favorites", now.group === "Favorites" && now.lines === 2 && now.focus === "Favorites" && now.hash === "#/live?group=favourites", now);
    await press("ArrowDown", "ArrowDown", 40);
    await press("Enter", "Enter", 13, "\r");
    const player = await evaluate(`for (let i = 0; i < 60 && !document.querySelector(".error-box"); i++) await new Promise((r) => setTimeout(r, 100));
      return { hash: location.hash, back: document.querySelector(".player .top a, .player a.btn").getAttribute("href") };`);
    expect("a channel opened from a group leads back to it", /^#\/live\/\d+\?list=favourites$/.test(player.hash) && player.back === "#/live?group=favourites", player);
    await press("Escape", "Escape", 27);
    now = await look(`lines().length === 2 && star(1)`);
    expect("and Escape returns there", now.group === "Favorites" && now.lines === 2, now);
    const under = await evaluate(`return navigation.entries().slice(0, navigation.currentEntry.index).map((e) => new URL(e.url).hash);`);
    expect("Back from the list does not play the channel again", !under.some((u) => /^#\/live\/\d/.test(u)), under);
    await click(star(1));
    now = await look(`lines().length === 1`);
    expect("a channel taken off in Favorites goes, and the next star has the keyboard", now.first === "Sample 3" && now.focus === "Sample 3 in Favorites", now);
    await press("Enter", "Enter", 13, "\r");
    now = await look(`group() === "All channels"`);
    expect("after the last one the page shows every channel", now.lines === CHANNELS && now.groups === "All channels,Odd,Even" && now.focus === "Sample 3 in Favorites", now);
    expect("and its address no longer says Favorites", now.hash === "#/live", now.hash);
    await sleep(300);
    now = await open("/live?group=favourites", `lines().length === ${CHANNELS} && star(1)`);
    expect("nor does it when the page opens on a group that is gone", now.group === "All channels" && now.hash === "#/live", now);

    // A server that refuses: the star turns back and the page says so. A slow
    // one: presses made while it answers end in one more write, the newest.
    await sleep(300);
    await net.intercept("*/favourite", "Request", (p) => net.fulfill(p, 500, { error: "internal", message: "Not now." }));
    await click(star(1));
    now = await look(`document.getElementById("toast").textContent.includes("could not")`);
    expect("a refused star turns back", now.one === "false" && now.toast.includes("Sample 1 could not be added") && now.groups === "All channels,Odd,Even", now);
    await net.stopIntercepting();
    const sent = [];
    let first = null;
    await net.intercept("*/favourite", "Request", (p) => {
      sent.push(p.request.method);
      return sent.length === 1 ? new Promise((r) => { first = () => r(net.fulfill(p, 204, null)); }) : net.fulfill(p, 204, null);
    });
    for (let i = 0; i < 4; i++) await click(star(1)); // on, off, on, off
    for (let i = 0; i < 40 && !first; i++) await sleep(50);
    expect("one write at a time", sent.join() === "PUT", sent);
    first?.();
    for (let i = 0; i < 40 && sent.length < 2; i++) await sleep(50);
    await sleep(200);
    now = await look();
    expect("then only the newest", sent.join() === "PUT,DELETE" && now.one === "false", { sent, now });
    await net.stopIntercepting();

    // Two presses, the second while the first is on its way: when writes fail, the star
    // goes back to what the server last confirmed, not to the press before.
    const twoPresses = async (n, answers) => {
      let release = null, count = 0;
      await net.intercept("*/favourite", "Request", (p) => {
        const answer = answers[count++] ? () => net.fulfill(p, 204, null) : () => net.fulfill(p, 500, { error: "internal", message: "Not now." });
        return count === 1 ? new Promise((r) => { release = () => r(answer()); }) : answer();
      });
      await click(star(n));
      for (let i = 0; i < 40 && !release; i++) await sleep(50);
      await click(star(n));
      release?.();
      for (let i = 0; i < 40 && count < 2; i++) await sleep(50);
      await sleep(300);
      await net.stopIntercepting();
      return [count, await evaluate(`return ${star(n)}.getAttribute("aria-pressed");`)].join();
    };
    const id = async (n) => (await api("GET", "/live/channels")).channels.find((c) => c.name === `Sample ${n}`).id;
    let after = await twoPresses(1, [false, false]);
    expect("on and off, both refused: still off", after === "2,false", after);
    after = await twoPresses(4, [true, false]);
    expect("on stored, off refused: on", after === "2,true", after);
    await api("PUT", `/live/channels/${await id(1)}/favourite`);
    await open("/live", `on(1) === "true"`);
    after = await twoPresses(1, [false, false]);
    expect("off and on, both refused: still a favorite", after === "2,true", after);

    // Favorites in the guide, scrolled away from the marker: a click on a star leaves the grid where it is.
    const many = (await api("GET", "/live/channels")).channels.slice(0, 40);
    for (const c of many) await api("PUT", `/live/channels/${c.id}/favourite`);
    await open("/live/guide?group=favourites", `group() === "Favorites" && document.querySelector(".guide-cell.programme")`);
    const kept = await evaluate(`const sleep = (ms) => new Promise((r) => setTimeout(r, ms)), g = document.querySelector(".guide-grid");
      const where = () => [Math.round(g.scrollTop), Math.round(g.scrollLeft)];
      g.scrollTop = 520; g.scrollLeft = 630;
      await sleep(400);
      const before = where(), box = g.getBoundingClientRect();
      const el = [...document.querySelectorAll(".live-star")].find((e) => e.getBoundingClientRect().top > box.top + 120);
      const id = el.dataset.channel;
      el.click();
      await sleep(400);
      return { before, after: where(), gone: !document.querySelector('.live-star[data-channel="' + id + '"]') };`);
    expect("a star far from the marker does not move the grid", kept.gone && kept.before[0] > 0 && kept.before[1] > 0 && String(kept.before) === String(kept.after), kept);
    await evaluate(`document.querySelector(".guide-grid").focus();`);
    await press("f", "KeyF", 70, "f");
    await sleep(400);
    const shown = await evaluate(`const g = document.querySelector(".guide-grid"); return [g.scrollTop, g.scrollLeft];`);
    expect("F goes back to the marker, which it acts on", String(shown) === "0,0", shown);
    for (const c of many) await api("DELETE", `/live/channels/${c.id}/favourite`);

    // The guide: F, and a click on the star.
    now = await open("/live/guide", `document.querySelector(".guide-cell.programme") && star(1)`);
    await press("f", "KeyF", 70, "f");
    now = await look(`on(1) === "true"`);
    expect("F in the guide adds the channel", now.one === "true" && now.focus === "Guide" && now.groups === "All channels,Favorites,Odd,Even", now);
    await click(star(2));
    now = await look(`on(2) === "true"`);
    expect("a click in the guide adds one and leaves the keyboard in the grid", now.two === "true" && now.focus === "Guide" && now.hash.startsWith("#/live/guide"), now);
    await click(tab("Favorites"));
    now = await look(`lines().length === 2`);
    expect("the guide's Favorites has both", now.lines === 2 && now.group === "Favorites", now);
    await press("ArrowDown", "ArrowDown", 40);
    await press("f", "KeyF", 70, "f");
    now = await look(`lines().length === 1`);
    // The page changes before the server has answered.
    for (let i = 0; i < 40 && (await mine()) !== now.first; i++) await sleep(100);
    expect("F there takes one off, and the row goes", now.first === (await mine()) && now.lines === 1 && now.focus === "Guide", now);
    await press("f", "KeyF", 70, "f");
    now = await look(`group() === "All channels"`);
    expect("after the last one the guide shows every channel", now.lines > 5 && now.focus === "Guide", now);
    await press("Enter", "Enter", 13, "\r");
    now = await look(`location.hash.startsWith("#/live/") && !location.hash.startsWith("#/live/guide")`);
    expect("and a channel opened then leads back to every channel", /^#\/live\/\d+\?guide=all$/.test(now.hash), now.hash);

    // A phone, as a kid's profile: its own list, and nothing wider than the screen.
    await api("PUT", `/live/channels/${(await api("GET", "/live/channels")).channels.find((c) => c.name === "Sample 2").id}/favourite`);
    const kids = (await api("GET", "/admin/profiles")).profiles;
    const admin = kids.find((p) => p.username === "dev").id;
    const kid = kids.find((p) => p.username === "Smoke Kid") || (await api("POST", "/admin/profiles", { name: "Smoke Kid", kid: true }));
    await api("PUT", `/admin/profiles/${kid.id}/pin`, { pin: "2468" });
    const { policy } = (await api("GET", "/admin/users")).users.find((u) => u.id === kid.id);
    await api("PUT", `/admin/users/${kid.id}/policy`, { ...policy, allow_live_tv: true });
    const as = (id, cred) => api("POST", "/auth/switch", { user_id: id, ...cred, device: { name: "smoke", platform: "web" }, cookie: true });
    await s("Emulation.setDeviceMetricsOverride", { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
    await as(kid.id, { pin: "2468" });
    try {
      now = await open("/live", `lines().length === ${CHANNELS} && star(1)`);
      expect("a kid's profile starts with its own empty list", now.two === "false" && now.groups === "All channels,Odd,Even", now);
      await click(star(1));
      now = await look(`on(1) === "true"`);
      const list = await evaluate(`const b = ${star(1)}.getBoundingClientRect(); return { wide: document.documentElement.scrollWidth, star: [b.width, b.height, b.right].map(Math.round) };`);
      expect("the IPTV page fits a phone, with a star to tap", now.one === "true" && list.wide <= 390 && list.star[0] >= 40 && list.star[1] >= 40 && list.star[2] <= 390, list);
      await open("/live/guide", `document.querySelector(".guide-cell.programme") && star(1)`);
      const grid = await evaluate(`const b = ${star(2)}.getBoundingClientRect(), c = ${star(2)}.closest(".guide-channel").getBoundingClientRect();
        document.elementFromPoint((b.left + b.right) / 2, (b.top + b.bottom) / 2).closest("button")?.click();
        return { wide: document.documentElement.scrollWidth, inside: b.right <= c.right + 1 && b.top >= c.top - 1 && b.bottom <= c.bottom + 1, star: [b.width, b.height] };`);
      now = await look(`on(2) === "true"`);
      expect("and so does the guide", now.two === "true" && now.hash.startsWith("#/live/guide") && grid.wide <= 390 && grid.inside, { now, grid });
      await sleep(300);
      expect("the kid's list is the kid's", await mine() === "Sample 1,Sample 2", await mine());
    } finally {
      await as(admin, { password: "devpassword" });
      await s("Emulation.clearDeviceMetricsOverride");
    }
    expect("and the admin's is as it was", await mine() === "Sample 2", await mine());
    if (exceptions().length) bad(`threw: ${exceptions()[0]}`);
  }

  // A new document, so nothing is left from the page before.
  async function freshGuide() {
    await s("Page.navigate", { url: "about:blank" });
    await s("Page.navigate", { url: `${base}/#/live/guide` });
  }

  // 28 March 2027 in London, ten past midnight: 01:00 to 02:00 does not happen.
  // One programme runs from 23:00 to 04:00 by the clock, which is four hours.
  async function clocks() {
    const midnight = Date.UTC(2027, 2, 28);
    await s("Emulation.setTimezoneOverride", { timezoneId: "Europe/London" });
    const { identifier } = await s("Page.addScriptToEvaluateOnNewDocument", { source: `Date.now = () => ${midnight + 10 * 60000};` });
    await net.intercept("*/live/guide?*", "Request", (p) => net.fulfill(p, 200, { from: 0, to: 0,
      channels: new URL(p.request.url).searchParams.get("channels").split(",").map((id) => ({ id: Number(id),
        programs: [{ start: midnight - HOUR, stop: midnight + 3 * HOUR, title: "Overnight", categories: [] }] })) }));
    await freshGuide();
    const got = await evaluate(`
      for (let i = 0; i < 60 && !document.querySelector(".guide-cell.programme"); i++) await new Promise((r) => setTimeout(r, 100));
      const cell = document.querySelector(".guide-cell.programme");
      const slot = parseFloat(getComputedStyle(document.querySelector(".guide-grid")).getPropertyValue("--guide-slot"));
      return { ticks: [...document.querySelectorAll(".guide-ticks span")].slice(0, 4).map((e) => e.textContent.replace(/[^0-9:]/g, "")),
        halves: cell && parseFloat(cell.style.width) / slot, early: cell && cell.classList.contains("early"), label: cell && cell.getAttribute("aria-label") };`);
    await net.stopIntercepting();
    await s("Page.removeScriptToEvaluateOnNewDocument", { identifier });
    await s("Emulation.setTimezoneOverride", { timezoneId: "" });
    if (!/^(12|00?):00,(12|00?):30,0?2:00,0?2:30$/.test(got.ticks.join())) bad(`the times over the clock change are ${got.ticks}`);
    if (got.halves !== 6 || !got.early || !/11:00|23:00/.test(got.label) || !/4:00/.test(got.label)) bad(`the programme over the clock change: ${JSON.stringify(got)}`);
  }
}
