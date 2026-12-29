// The phone remote's part of scripts/web-smoke.mjs, at a phone's width, with
// two pretend TVs (fake-tv.mjs): a TV that is not paired must not be listed;
// the code pairs one; a title sent from its page plays there; every control
// reaches the TV as the right command; a TV that will not play keeps nothing
// from playing on; playback moves TV to TV, to this browser and back, from full
// screen too, and from the saved place while the film is still loading; a move
// that fails here leaves the TV alone afterwards; and a TV that goes off, comes
// back and is removed shows as such.

import { FakeTV } from "./fake-tv.mjs";

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export async function phoneRemote({ s, evaluate, base, movie, fail, exceptions, shot = async () => {} }) {
  console.log("phone remote: pair, play on TV, controls, move, off and on, remove");
  const bad = (what) => fail("phone remote", what);
  const until = async (what, fn, n = 80) => {
    for (let i = 0; i < n; i++) {
      const v = await fn();
      if (v) return v;
      await sleep(150);
    }
    throw new Error(what);
  };
  // What the page shows, and pressing what a person would.
  const page = (expr) => evaluate(`const $ = (q) => document.querySelector(q); const shown = (q) => !!$(q) && $(q).getClientRects().length > 0; return ${expr};`);
  const see = (what, expr) => until(what, () => page(expr));
  const tap = async (sel) => {
    await see(`${sel} is not there to press`, `shown(${JSON.stringify(sel)}) && !$(${JSON.stringify(sel)}).disabled`);
    await evaluate(`document.querySelector(${JSON.stringify(sel)}).click()`);
  };
  const open = (path) => s("Page.navigate", { url: `${base}/#${path}` });
  const label = (l) => `.remote-panel [aria-label="${l}"]`;

  await s("Emulation.setDeviceMetricsOverride", { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
  const den = new FakeTV(base, "Den TV"), attic = new FakeTV(base, "Attic TV");
  const heard = (tv, what, test) => until(`${tv.name} never got ${what}: ${JSON.stringify(tv.got.slice(-3))}`, () => tv.got.find(test));
  try {
    await den.start();
    await attic.start();
    await open("/remote");
    await see("no pairing form", `shown(".remote .pair-form")`);
    // Same account, not paired: neither TV may be named.
    if (await page(`/Den TV|Attic TV/.test($("#view").innerText)`)) bad("a TV that was never paired is listed");
    await shot("1-unpaired");
    const { code, url } = await den.code();
    if (!url.endsWith(`/#/remote/pair/${code.replace("-", "")}`)) bad(`the QR code's address is ${url}`);
    await open(`/remote/pair/${code.replace("-", "")}`);
    await see("the QR code's page has no code filled in", `$(".pair-code-input") && $(".pair-code-input").value`);
    const filled = await page(`$(".pair-code-input").value`);
    if (filled !== code) bad(`the page shows ${filled} and the TV ${code}`);
    if (den.phones.length) bad("opening the link paired without a press");
    await shot("2-pair");
    await tap(".pair-form button");
    await see("no remote after pairing", `location.hash === "#/remote" && shown(".remote-pad")`);
    if (den.phones.length !== 1) bad(`the TV lists ${den.phones.length} phones after pairing one`);
    await shot("3-idle");

    // Play on TV, from the title's page.
    await open(`/item/${movie}`);
    await tap('.hero button[title="Play on TV"]');
    await until("the title did not start on the TV", () => den.playback);
    const title = await page(`$(".hero h1").textContent`);
    await open("/remote");
    await see("the title on the TV is not shown", `$(".remote-now h2") && $(".remote-now h2").textContent === ${JSON.stringify(title)}`);
    // A film has no next episode, and pause stays in the middle of its row.
    if (!await page(`$('${label("Next episode")}').disabled`)) bad("Next episode can be pressed for a film");
    const off = await page(`(() => { const mid = (q) => { const r = $(q).getBoundingClientRect(); return r.left + r.width / 2; }; return mid(".remote-transport") - mid(".remote-transport .pc-main"); })()`);
    if (Math.abs(off) > 1) bad(`pause is ${off} px off the middle`);
    await shot("4-playing");
    // Let go where it was taken, a slider sends no change. It must move on.
    const taken = await evaluate(`const b = document.querySelector('${label("Position")}'); b.dispatchEvent(new Event("input")); b.dispatchEvent(new Event("pointerup")); return Number(b.value);`);
    await see("the position bar stands still after a touch that moved nothing", `Number($('${label("Position")}').value) > ${taken}`);
    // Word from the TV replaces neither a button with the focus nor one being pressed.
    await evaluate(`window.held = [document.querySelector(".remote-list .btn-danger"), document.querySelector('${label("Mute")} svg')]; held[0].focus();`);
    await den.report();
    await sleep(700);
    if (!await page(`held[1] && held.every((e) => e.isConnected) && document.activeElement === held[0]`)) bad("a report from the TV took the focus or a button away");

    await tap(label("Pause"));
    await see("Pause did not turn into Play", `shown(${JSON.stringify(label("Play"))})`);
    if (den.playback.state !== "paused") bad("Pause did not pause the TV");
    await evaluate(`const b = document.querySelector('${label("Position")}'); b.value = 9000; b.dispatchEvent(new Event("input")); b.dispatchEvent(new Event("change"));`);
    await heard(den, "the seek", (c) => c.type === "seek" && c.position_ms === 9000);
    await tap(label("Forward 30 seconds"));
    await heard(den, "the jump", (c) => c.type === "seek_by" && c.offset_ms === 30000);
    await tap(label("Mute"));
    await heard(den, "mute", (c) => c.type === "volume" && c.muted === true);
    await evaluate(`const b = document.querySelector('${label("Subtitles")}'); b.value = "en"; b.dispatchEvent(new Event("change"));`);
    await heard(den, "the subtitle", (c) => c.type === "subtitle" && c.track_id === "en");
    // Presses in a burst arrive once each and in order.
    const burst = ["Up", "Right", "Right", "Down", "Left", "Select", "Back", "Home"];
    await evaluate(`for (const k of ${JSON.stringify(burst)}) document.querySelector('.remote-pad [aria-label="' + k + '"]').click()`);
    await until("the direction buttons did not all arrive", () => den.got.filter((c) => c.type === "key").length >= burst.length);
    const keys = den.got.filter((c) => c.type === "key").map((c) => c.key).join(" ");
    if (keys !== burst.join(" ").toLowerCase()) bad(`the TV got "${keys}"`);
    await evaluate(`document.querySelector(".remote-text input").value = "harbor"; document.querySelector(".remote-text button").click();`);
    await heard(den, "the typed text", (c) => c.type === "text" && c.text === "harbor");
    await tap(label("Play"));

    // A second TV: one that will not play leaves the first playing.
    await evaluate(`const i = document.querySelector(".remote > .section .pair-code-input"); i.value = ${JSON.stringify((await attic.code()).code)}; i.form.querySelector("button").click();`);
    await see("the second TV is not offered", `document.querySelectorAll(".remote-tvs button").length === 2`);
    const pick = async (tv) => {
      await evaluate(`[...document.querySelectorAll(".remote-tvs button")].find((b) => b.textContent === "${tv}").click()`);
      await see(`${tv} was not chosen`, `$(".remote-tvs .is-current") && $(".remote-tvs .is-current").textContent === "${tv}" && shown(".remote-options .btn:last-child")`);
    };
    const moveTo = async (where) => {
      await tap(".remote-options .btn:last-child");
      await see("no list of places to move to", `shown(".chooser .choice")`);
      if (where === "Attic TV") await shot("5-move");
      await evaluate(`[...document.querySelectorAll(".chooser .choice")].find((b) => b.textContent.startsWith("${where}")).click()`);
    };
    await pick("Den TV");
    attic.refuse = true;
    await moveTo("Attic TV");
    await heard(attic, "the title it refuses", (c) => c.type === "open");
    await see("a TV that cannot play is not said", `/could not|did not/i.test($("#toast").textContent)`);
    if (!den.playback) bad("the first TV stopped although the second never played");
    attic.refuse = false;
    await moveTo("Attic TV");
    await until("playback did not move to the second TV", () => attic.playback && !den.playback);

    // To this browser, which stops the TV only once it plays here; and back.
    await pick("Attic TV");
    await moveTo("This device");
    await see("nothing plays in this browser", `$(".player video") && $(".player video").currentTime > 0.3`);
    await until("the TV was not stopped", () => !attic.playback);
    // Only the player itself shows in full screen, so asking which TV ends it.
    await s("Runtime.evaluate", { expression: `document.querySelector(".player").requestFullscreen()`, awaitPromise: true, userGesture: true });
    if (!await page(`!!document.fullscreenElement`)) bad("the player did not go full screen, so this proves nothing");
    await tap('.player button[title="Play on TV"]');
    await see("two TVs, and no question which", `shown(".chooser .choice")`);
    if (await page(`!!document.fullscreenElement`)) bad("the list of TVs is behind a player in full screen");
    await tap(".chooser .choice");
    await see("the browser still plays after the TV took over", `!$(".player")`);
    await until("the TV did not take over", () => den.playback || attic.playback);

    // An episode with one after it: Next episode plays that one.
    const eps = await evaluate(`const j = (p) => fetch("/api/v1" + p).then((r) => r.json());
      const show = (await j("/search?q=Quiet%20Street")).items.find((i) => i.kind === "show");
      const season = (await j("/items/" + show.id + "/children")).items[0];
      return (await j("/items/" + season.id + "/children")).items.map((i) => ({ id: i.id, title: i.title }));`);
    await den.stop();
    await den.play(eps[0].id, 0);
    await den.report();
    await open("/remote");
    await pick("Den TV");
    await see("the episode is not named", `$(".remote-now h2").textContent === ${JSON.stringify(eps[0].title)} && /Quiet Street S01E01/.test($(".remote-now p").textContent)`);
    await tap(label("Next episode"));
    await see("Next episode did not show the next one", `$(".remote-now h2").textContent === ${JSON.stringify(eps[1].title)}`);
    await den.stop();
    await den.report();

    // Sent before the film has loaded, it goes on from the saved place, not from 0.
    await attic.stop();
    await attic.report();
    await den.play(movie, 40000);
    await den.stop();
    await den.report();
    const place = await evaluate(`return ((await fetch("/api/v1/items/${movie}").then((r) => r.json())).watch || {}).position_ms`);
    if (!(place >= 40000)) bad(`the saved place is ${place}, so this proves nothing`);
    // A film given to the page's player goes nowhere until the real src is back.
    await evaluate(`window.realSrc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, "src");
      Object.defineProperty(HTMLMediaElement.prototype, "src", { ...realSrc, set() { window.held = true; } }); window.held = false;`);
    await open(`/play/${movie}`);
    await see("no player", `!!$(".player video") && window.held === true`);
    if (await page(`$(".player video").readyState`)) bad("the film loaded although it was held back, so this proves nothing");
    await tap('.player button[title="Play on TV"]');
    await see("two TVs, and no question which", `shown(".chooser .choice")`);
    await evaluate(`[...document.querySelectorAll(".chooser .choice")].find((b) => b.textContent.startsWith("Den TV")).click()`);
    await until("the film sent while loading did not start on the TV", () => den.playback);
    const sent = den.got.filter((c) => c.type === "open").pop().position_ms;
    if (sent !== place) bad(`a film sent while it loads starts at ${sent}, and its place is ${place}`);
    await evaluate(`Object.defineProperty(HTMLMediaElement.prototype, "src", realSrc);`);

    // A move to this browser that cannot play here is over: playing the title
    // later is no move, and leaves the TV alone.
    await open("/remote");
    await pick("Den TV");
    await evaluate(`window.realFetch = window.fetch;
      window.fetch = (u, o) => (/playback\\/sessions$/.test(u) && o && o.method === "POST"
        ? Promise.resolve(new Response('{"error":"unplayable","message":"Not in this test."}', { status: 422, headers: { "Content-Type": "application/json" } })) : realFetch(u, o));`);
    await moveTo("This device");
    await see("a title that cannot play here does not say so", `/cannot play in the browser/.test($(".player")?.innerText || "")`);
    await evaluate(`window.fetch = realFetch;`);
    await open(`/play/${movie}?start=1000&before=done`);
    await see("nothing plays in this browser", `$(".player video") && $(".player video").currentTime > 1.3`);
    await sleep(500);
    if (!den.playback || den.got.pop().type === "stop") bad("playing a title here stopped the TV, although nothing was moved");
    // The same while a film that played loads again, as after a dropped connection.
    await evaluate(`document.querySelector(".player video").currentTime = 20;`);
    await see("the film did not go to 20 s", `$(".player video").currentTime > 20.5`);
    const was = await evaluate(`const v = document.querySelector(".player video"); const at = v.currentTime * 1000; v.removeAttribute("src"); v.load();
      await new Promise((r) => setTimeout(r, 400)); return v.readyState ? -1 : at;`);
    if (was < 20000) bad("the film did not go back to loading, so this proves nothing");
    await tap('.player button[title="Play on TV"]');
    await see("two TVs, and no question which", `shown(".chooser .choice")`);
    await evaluate(`[...document.querySelectorAll(".chooser .choice")].find((b) => b.textContent.startsWith("Attic TV")).click()`);
    await until("the film sent while loading again did not start on the TV", () => attic.playback);
    const again = attic.got.filter((c) => c.type === "open").pop().position_ms;
    if (Math.abs(again - was) > 1000) bad(`a film sent while it loads again starts at ${again}, and it was at ${was}`);
    await attic.stop();
    await attic.report();
    await den.stop();
    await den.report();

    // Off, on again with nobody pairing, then removed.
    await open("/remote");
    await den.play(movie, 0);
    await den.report();
    await pick("Den TV");
    const tv = den;
    await shot("6-two-tvs");
    tv.close();
    await see("a TV that went off still has controls", `/is off/.test($(".remote-now h2").textContent) && !shown(".remote-pad")`);
    await shot("7-off");
    tv.stopped = false;
    await tv.connect();
    await see("a TV that came back has no controls", `shown(".remote-pad")`);
    await evaluate(`window.confirm = () => true; for (const b of document.querySelectorAll(".remote-list .btn-danger")) b.click()`);
    await see("a removed TV is still listed", `!$(".remote-row") && /No TV is paired/.test($("#view").innerText)`);
    await until("the TVs still list this phone", () => !den.phones.length && !attic.phones.length);
    const wide = await page("document.documentElement.scrollWidth");
    if (wide > 391) bad(`the page is ${wide}px wide on a 390px screen`);
    const text = await page(`$("#view").innerText`);
    if (/\b(null|undefined|NaN)\b/.test(text)) bad(`the page shows junk: ${text.slice(0, 200)}`);
  } catch (e) {
    bad(e.message);
    await shot("failed");
  } finally {
    for (const tv of [den, attic]) {
      await tv.stop().catch(() => {});
      tv.close();
    }
    await s("Emulation.clearDeviceMetricsOverride");
  }
  if (exceptions().length) bad(`threw: ${exceptions()[0]}`);
}
