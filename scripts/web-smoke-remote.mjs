// The phone remote's part of scripts/web-smoke.mjs, at a phone's width, with
// two pretend TVs (fake-tv.mjs): a TV that is not paired must not be listed;
// the code pairs one; a title sent from its page plays there; every control
// reaches the TV as the right command; a TV that will not play keeps nothing
// from playing on; playback moves TV to TV, to this browser and back, from full
// screen too, and from the saved place while the film is still loading; a move
// that fails here leaves the TV alone afterwards; a TV that starts to play does
// not take the remote; one move at a time; a move here goes by what the TV plays
// now, and says when the TV may play on; and a TV that goes off, comes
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
    // An invited device has no remote, whatever address it opens.
    const remoteIs = (v) => evaluate(`(await import(new URL("js/app.js", document.baseURI))).state.me.remote = ${v};`);
    await remoteIs(false);
    for (const at of ["/remote/pair/BCDFGHJK", "/remote"]) {
      await open(at);
      await see(`${at} does not say who may use it`, `/Only an account/.test($("#view").innerText)`);
      if (await page(`!!$(".pair-form")`)) bad(`${at} shows a pairing form to an invited device`);
    }
    await remoteIs(true);
    // With no TV paired, the film goes on here until the viewer leaves it.
    await open(`/play/${movie}?start=1000&before=done`);
    await see("nothing plays in this browser", `$(".player video") && $(".player video").currentTime > 1.3`);
    await tap('.player button[title="Play on TV"]');
    await see("no word that a TV must be paired first", `shown(".chooser .choice") && /Pair a TV/.test($(".chooser").innerText)`);
    await shot("0-none-paired");
    const ran = await page(`$(".player video").currentTime`);
    await see("the film stopped although no TV has it", `$(".player video") && !$(".player video").paused && $(".player video").currentTime > ${ran} + 0.3`);
    await tap(".chooser .choice");
    await see("Pair a TV does not lead to the remote", `location.hash === "#/remote" && shown(".pair-form")`);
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
      await see(`${tv} is not offered`, `[...document.querySelectorAll(".remote-tvs button")].some((b) => b.textContent === "${tv}")`);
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
    // It plays on while the viewer chooses, and the TV goes on from there.
    await sleep(1500);
    const chosenAt = await page(`$(".player video").currentTime * 1000`);
    await tap(".chooser .choice");
    await see("the browser still plays after the TV took over", `!$(".player")`);
    await until("the TV did not take over", () => den.playback || attic.playback);
    const from = [den, attic].find((tv) => tv.playback).got.filter((c) => c.type === "open").pop().position_ms;
    if (from < chosenAt) bad(`the TV starts at ${from}, and the film was at ${chosenAt} when it was chosen`);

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

    // What is held or open when another episode starts was meant for the one before.
    let on = 1;
    const turn = async () => {
      on = 1 - on;
      await den.stop();
      await den.play(eps[on].id, 0);
      await den.report();
      await see("the TV's new episode is not shown", `$(".remote-now h2").textContent === ${JSON.stringify(eps[on].title)}`);
    };
    const dropped = async (what, type) => {
      await see(`${what} for the episode before is not said to be dropped`, `/no longer playing/.test($("#toast").textContent)`);
      await sleep(300);
      if (den.got.some((c) => c.type === type && c.playback_id === den.playback.id)) bad(`${what} for the episode before reached the next one`);
      await evaluate(`document.querySelector("#toast").textContent = "";`);
    };
    await evaluate(`const b = document.querySelector('${label("Position")}'); b.value = 5000; b.dispatchEvent(new Event("input"));`);
    await turn();
    if (await page(`Number($('${label("Position")}').value)`) >= 5000) bad("the bar stands where the finger left it in the episode before");
    await evaluate(`const b = document.querySelector('${label("Position")}'); b.value = 6000; b.dispatchEvent(new Event("input")); b.dispatchEvent(new Event("change"));`);
    await dropped("a drag", "seek");
    // The same when the finger was down but had not moved yet.
    await evaluate(`document.querySelector('${label("Position")}').dispatchEvent(new Event("pointerdown"));`);
    await turn();
    await evaluate(`const b = document.querySelector('${label("Position")}'); b.value = 6000; b.dispatchEvent(new Event("input")); b.dispatchEvent(new Event("change"));`);
    await dropped("a drag that began late", "seek");
    await evaluate(`document.querySelector('${label("Subtitles")}').dispatchEvent(new Event("pointerdown"));`);
    await turn();
    await evaluate(`const b = document.querySelector('${label("Subtitles")}'); b.value = "en"; b.dispatchEvent(new Event("change"));`);
    await dropped("a subtitle", "subtitle");
    const pickPlace = (where) => evaluate(`[...document.querySelectorAll(".chooser .choice")].find((b) => b.textContent.startsWith("${where}")).click()`);
    const places = async () => {
      await tap(".remote-options .btn:last-child");
      await see("no list of places to move to", `shown(".chooser .choice")`);
    };
    await places();
    await turn();
    await pickPlace("This device");
    await dropped("a move", "stop");
    if (await page(`location.hash`) !== "#/remote") bad("the episode before was moved here although the TV plays another");
    // Nor can it go to a TV that went off while the list was open.
    await places();
    attic.close();
    await see("the second TV still shows as on", `/· ?Off|Off ·/.test($(".remote-list").innerText)`);
    await pickPlace("Attic TV");
    await see("a TV that went off meanwhile is not said to be off", `/not on any more/.test($("#toast").textContent)`);
    attic.stopped = false;
    await attic.connect();
    // Moving ends with a stop, so a TV that cannot stop is not moved from.
    den.cannot = ["stop"];
    await den.report();
    await see("Move to is offered for a TV that cannot stop", `!shown(".remote-options .btn:last-child")`);
    den.cannot = [];
    await den.report();

    // Word that was held up on its way does not set the clock back; a new
    // connection may, to a server whose clock was set.
    await open("/");
    await evaluate(`window.RealSource = EventSource; window.EventSource = class extends RealSource { constructor(u) { super(u); window.source = this; } };`);
    await open("/remote");
    await see("no remote", `!!window.source && shown(".remote-pad")`);
    const clock = await evaluate(`const m = await import(new URL("js/remote.js", document.baseURI));
      const old = (ms) => source.dispatchEvent(new MessageEvent("ping", { data: JSON.stringify({ now: Date.now() - ms }) }));
      const off = () => m.serverNow() - Date.now();
      old(8000); const late = off();
      window.dispatchEvent(new Event("online")); old(60000); const anew = off();
      window.EventSource = RealSource; return { late, anew };`);
    if (clock.late < -2000) bad(`a late event set the clock back by ${-clock.late} ms`);
    if (clock.anew > -50000) bad("a new connection's clock is not believed");

    // The pretend TV follows the rules too: nothing late is obeyed or started.
    const was2 = den.playback.id;
    await den.obey({ id: "late", type: "pause", playback_id: was2, expires_at: den.now() - 1 });
    if (den.playback.state !== "playing") bad("the pretend TV obeyed a command that came too late");
    const call = den.call;
    den.call = async function (path, ...rest) { if (path === "/playback/sessions") await sleep(400); return call.call(this, path, ...rest); };
    await den.obey({ id: "slow-start", type: "open", item_id: movie, expires_at: den.now() + 200 }).catch(() => {});
    den.call = call;
    if (den.playback) bad("the pretend TV started a title after its time was up");
    await den.report();

    // From the second episode, whose page came straight after the first one's:
    // the TV has it, and the first must not start again here.
    await open(`/play/${eps[0].id}?start=0&before=done`);
    await see("nothing plays in this browser", `$(".player video") && $(".player video").currentTime > 0.3`);
    await evaluate(`location.hash = "/play/${eps[1].id}?start=0&before=done";`);
    await see("the second episode does not play", `$(".player video") && $(".player").textContent.includes(${JSON.stringify(eps[1].title)}) && $(".player video").currentTime > 0.3`);
    // Word that is not the promised one is no reason to stop here.
    await evaluate(`window.realFetch = window.fetch;
      window.fetch = (u, o) => (/commands$/.test(u) ? Promise.resolve(new Response("", { status: 202 })) : realFetch(u, o));`);
    const send = async () => {
      await tap('.player button[title="Play on TV"]');
      await see("two TVs, and no question which", `shown(".chooser .choice")`);
      await pickPlace("Den TV");
    };
    await send();
    await see("an answer that says nothing is taken for playing", `/did not say/.test($("#toast").textContent) && !!$(".player video")`);
    await evaluate(`window.fetch = realFetch;`);
    await send();
    await until("the episode did not start on the TV", () => den.playback);
    await see("the player is still here", `!$(".player")`);
    await sleep(1000);
    if (await page(`!!$(".player")`)) bad("another episode started here after the TV took over");
    await den.stop();
    await den.report();

    // A pick for several people plays alone on the TV too, from its page and from
    // the player, and stays so when it moves, here included.
    const alone = eps[0].id;
    const lastOpen = (tv) => tv.got.filter((c) => c.type === "open").pop();
    await open(`/item/${alone}?just=1`);
    await tap('.hero button[title="Play on TV"]');
    await see("two TVs, and no question which", `shown(".chooser .choice")`);
    await pickPlace("Den TV");
    await until("the pick did not start on the TV", () => den.playback);
    if (lastOpen(den).just_this !== true) bad("the TV is not told that a pick plays alone, so the next episode may start");
    await open("/remote");
    await pick("Den TV");
    await moveTo("Attic TV");
    await until("the pick did not move to the second TV", () => attic.playback && !den.playback);
    if (lastOpen(attic).just_this !== true) bad("a pick that moved to another TV no longer plays alone");
    await pick("Attic TV");
    await moveTo("This device");
    await see("the pick does not play here", `$(".player video") && $(".player video").currentTime > 0.3`);
    if (!await page(`/[?&]just=1/.test(location.hash)`)) bad("a pick that moved here no longer plays alone");
    await until("the TV was not stopped", () => !attic.playback);
    await send();
    await until("the pick did not go back to the TV", () => den.playback);
    if (lastOpen(den).just_this !== true) bad("a pick sent from the player no longer plays alone");
    await see("the browser did not go back to the pick's page", `location.hash === "#/item/${alone}?just=1"`);
    // Any other title is sent as before.
    await open(`/item/${alone}`);
    await tap('.hero button[title="Play on TV"]');
    await see("two TVs, and no question which", `shown(".chooser .choice")`);
    await pickPlace("Attic TV");
    await until("the episode did not start on the TV", () => attic.playback);
    if ("just_this" in lastOpen(attic)) bad("an ordinary title is sent as a pick");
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

    // Moved here with a picture subtitle chosen before the film has started: the
    // player loads again, and it is still the move that stops the TV.
    await open("/remote");
    await pick("Den TV");
    await evaluate(`window.held = false; Object.defineProperty(HTMLMediaElement.prototype, "src", { ...realSrc, set() { window.held = true; } });`);
    await moveTo("This device");
    await see("no player with a picture subtitle", `!!$(".player video") && window.held === true && [...document.querySelectorAll('.player select[aria-label="Subtitles"] option')].some((o) => o.value.startsWith("picture-"))`);
    if (await page(`$(".player video").currentTime`)) bad("the film started although it was held back, so this proves nothing");
    await evaluate(`Object.defineProperty(HTMLMediaElement.prototype, "src", realSrc);
      const menu = document.querySelector('.player select[aria-label="Subtitles"]');
      menu.value = [...menu.options].find((o) => o.value.startsWith("picture-")).value; menu.dispatchEvent(new Event("change"));`);
    await see("the film with its subtitle does not play here", `location.hash.includes("burn=") && $(".player video") && $(".player video").currentTime > 0.3`);
    await until("the TV plays on after a move here with a subtitle", () => !den.playback);
    den.got.length = 0; // so that the next step sees only its own
    await den.play(movie, 1000);
    await den.report();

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
    if (!den.playback || den.got.some((c) => c.type === "stop")) bad("playing a title here stopped the TV, although nothing was moved");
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

    // With two TVs, one that starts to play does not take the remote. The page
    // is loaded afresh, so that no TV was picked before.
    await open("/remote");
    await see("the remote does not open", `$(".remote")`); // a reload at once can load the page before it
    await s("Page.reload");
    await see("no TV is shown after a reload", `$(".remote-tvs .is-current")`);
    const first = await page(`$(".remote-tvs .is-current").textContent`);
    const [one, two] = first === "Den TV" ? [den, attic] : [attic, den];
    await two.play(movie, 0);
    await two.report();
    await see("the other TV cannot take playback, so this proves nothing", `document.querySelectorAll(".remote-tvs button").length === 2`);
    await sleep(700);
    if (await page(`$(".remote-tvs .is-current").textContent`) !== first) bad("a TV that started to play took the remote from the one on screen");
    await two.stop();
    await two.report();

    // One move at a time, also after the page was left and opened again.
    await one.play(movie, 1000);
    await one.report();
    await pick(one.name);
    const start = two.play;
    let begin;
    const allowed = new Promise((r) => { begin = r; });
    two.play = async function (...a) { await allowed; return start.apply(this, a); };
    const canMove = `!$(".remote-options .btn:last-child").disabled`;
    await moveTo(two.name);
    await heard(two, "the title", (c) => c.type === "open" && !two.playback);
    await see("a second move is offered during the first", `!(${canMove})`);
    await open("/");
    await see("Home does not open", `!$(".remote")`);
    await open("/remote");
    await pick(one.name);
    if (await page(canMove)) bad("a second move is offered during the first, after leaving the page");
    begin();
    await until("the move did not end", () => two.playback && !one.playback);
    two.play = start;
    await pick(two.name);
    await see("no move is offered after the first is over", canMove);

    // To this browser, by what the TV plays now. The page is made to miss it, as
    // after a lost connection.
    await evaluate(`window.RealSource = EventSource; window.EventSource = class extends RealSource { constructor(u) { super(u); window.source = this; } };`);
    await open("/");
    await see("Home does not open", `!$(".remote")`);
    await open("/remote");
    await pick(two.name);
    await evaluate(`source.close();`);
    await two.stop();
    await two.play(eps[0].id, 0);
    await two.report();
    await moveTo("This device");
    await see("a title the TV left while the connection was gone is moved here", `/no longer playing/.test($("#toast").textContent)`);
    if (await page(`location.hash`) !== "#/remote") bad("the title before was moved here although the TV plays another");
    // Nor does the answer open the player once the viewer has left the page.
    await evaluate(`window.EventSource = RealSource; window.realFetch = window.fetch; window.asked = 0;
      window.fetch = (u, o) => (/remote\\/devices$/.test(u) ? (window.asked++, new Promise((r) => { window.answer = r; }).then(() => realFetch(u, o))) : realFetch(u, o));`);
    await open("/");
    await see("Home does not open", `!$(".remote")`);
    await open("/remote");
    await pick(two.name);
    await evaluate(`window.asked = 0;`);
    await moveTo("This device");
    await see("the server is not asked what the TV plays", `window.asked === 1`);
    await open("/");
    await see("Home does not open", `!$(".remote")`);
    await evaluate(`answer();`);
    await sleep(700);
    if (await page(`!!$(".player")`)) bad("the player opened after the viewer had left the remote");
    // An answer that never comes: the page says so in its own words, and offers a move again.
    await evaluate(`window.fetch = (u, o) => (/remote\\/devices$/.test(u) ? new Promise((_, no) => { if (o.signal) o.signal.addEventListener("abort", () => no(o.signal.reason)); }) : realFetch(u, o));
      document.querySelector("#toast").textContent = "";`);
    await open("/remote");
    await pick(two.name);
    await moveTo("This device");
    await see("nothing is said when the server does not answer", `$("#toast").textContent === "Could not reach the server."`);
    await see("no move is offered after an answer that never came", canMove);
    // The answer about a move between TVs is lost: both may play, and that is said. First
    // the second try is told that the server has the move; then the time is up.
    const lostMove = async (what, answer) => {
      await evaluate(`document.querySelector("#toast").textContent = ""; window.tries = 0;
        window.fetch = (u, o) => (/transfer$/.test(u) ? (window.tries++, ${answer}) : realFetch(u, o));`);
      await moveTo(one.name);
      await see(`${what}: it is not said that both TVs may play`, `/may be playing on both/.test($("#toast").textContent)`);
      await see(`${what}: no move is offered afterwards`, canMove);
    };
    await lostMove("a lost connection", `window.tries === 1 ? Promise.reject(new TypeError("Failed to fetch"))
      : Promise.resolve(new Response('{"error":"duplicate_command","message":"Sent before."}', { status: 409, headers: { "Content-Type": "application/json" } }))`);
    await evaluate(`window.realNow = Date.now;`);
    await lostMove("a move without an answer", `(Date.now = () => realNow() + 30000, Promise.reject(new DOMException("signal timed out", "TimeoutError")))`);
    await evaluate(`Date.now = realNow;`);
    // A TV that cannot be reached may be playing on, which is said.
    await evaluate(`window.fetch = (u, o) => (/commands$/.test(u) ? Promise.resolve(new Response('{"error":"tv_offline","message":"That TV is not on."}',
      { status: 409, headers: { "Content-Type": "application/json" } })) : realFetch(u, o));`);
    await open("/remote");
    await pick(two.name);
    await moveTo("This device");
    await see("nothing is said when the TV could not be stopped", `/may still be playing/.test($("#toast").textContent)`);
    await evaluate(`window.fetch = realFetch;`);
    for (const t of [den, attic]) {
      await t.stop();
      await t.report();
    }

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
