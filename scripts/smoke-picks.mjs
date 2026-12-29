// What should we watch? when something changes while its page is open or left:
// part of web-smoke.mjs, which runs it after the profile picker has made the
// kid's profile. helpers is what its other picks checks use in the page.

export async function picksGuards({ s, base, evaluate, fail, helpers, exceptions }) {
  console.log("what should we watch: kept, restricted and overtaken picks");
  const page = `${helpers}
    const { api } = await import("/js/api.js");
    const real = window.fetch;
    // on(fn) sees each request first: fn(path, method, body) may give an answer or a promise of one.
    const on = (fn) => { window.fetch = (u, o = {}) => fn(String(u).replace(/^.*\\/api\\/v1/, ""), o.method || "GET", o.body ? JSON.parse(o.body) : null, () => real(u, o)) || real(u, o); };
    const off = () => { window.fetch = real; };
    const json = (body) => Promise.resolve(new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } }));
    const gate = () => { let open; const p = new Promise((r) => { open = r; }); return { p, open }; };
    const at = async (hash, cond) => { location.hash = hash; return until(cond); };
    const choices = async () => {
      await at("#/", () => document.querySelector(".picks-entry"));
      await at("#/picks", () => document.querySelector(".picks h1"));
      if (button("Change choices")) await answered(() => button("Change choices").click());
      for (const n of ["mood", "audience"]) document.querySelector('input[name="pick-' + n + '"][value=""]').click();
      kind("");
      const recent = [...document.querySelectorAll(".pick-more label")].find((l) => l.textContent.includes("30 days")).querySelector("input");
      if (recent.checked) recent.click(); // earlier checks have played much of a small library
    };
    const kind = (v) => {
      const el = document.querySelector('select[aria-label="Movies or TV"]');
      el.value = v;
      el.dispatchEvent(new Event("change"));
    };
    const pressButton = (text) => answered(() => button(text).click());
    const back = async (n) => { await at("#/", () => document.querySelector(".picks-entry")); await at("#/picks", () => document.querySelector(".picks h1")); return shown(); };
    const lead = () => document.querySelector(".pick-lead").innerText;`;
  const check = async (what, code) => {
    let why;
    try {
      why = await evaluate(`${page} try { ${code} } finally { off(); }`);
    } catch (e) { why = e.message; }
    if (!why && exceptions().length) why = `threw: ${exceptions()[0]}`;
    if (why) fail(`what should we watch: ${what}`, why);
  };
  await s("Page.navigate", { url: "about:blank" });
  await s("Page.navigate", { url: `${base}/#/` });

  await check("access that changed", `
    const kid = (await api("/admin/profiles")).profiles.find((p) => p.username === "Smoke Kid");
    const set = (body) => api("/admin/profiles/" + kid.id, { method: "PUT", body });
    await set({ shared_picks: true, max_content_rating: "" });
    try {
      await choices();
      [...document.querySelectorAll(".pick-people label")].find((l) => l.innerText.includes("Smoke Kid")).click();
      await pressButton("Find something");
      const before = shown();
      const closed = async (ids) => (await Promise.all(ids.map((id) => api("/items/" + id)))).filter((i) => i.content_rating !== "G").map((i) => i.title);
      if (!(await closed(before)).length) return "every pick is rated G, so this proves nothing";

      // Restricted: Play and Details both say that nothing else may start.
      const details = cards()[0].querySelector('[aria-label^="Details"]').getAttribute("href");
      if (!/\\?just=1(&episode=\\d+)?$/.test(details)) return "Details of a pick made with a kid leads to " + details;

      // Not answered: nothing kept shows. Then the kid's limit is lower.
      on((path) => (path === "/picks" ? Promise.reject(new TypeError("offline")) : null));
      await at("#/", () => document.querySelector(".picks-entry"));
      await at("#/picks", () => document.querySelector(".picks .error-box"));
      if (shown().length || !button("Try again")) return "picks that could not be checked are shown";
      off();
      await set({ max_content_rating: "G" });
      await pressButton("Try again");
      const still = await closed(shown());
      if (still.length) return "still shown, over the kid's new limit: " + still;
      if (!lead().includes("With Smoke Kid")) return "the picks no longer say who they are with";

      // No longer sharing: the picks made together go.
      await set({ shared_picks: false });
      await at("#/", () => document.querySelector(".picks-entry"));
      await at("#/picks", () => document.querySelector(".picks h1"));
      if (shown().length || !button("Find something")) return "picks with someone who stopped sharing are still shown";
    } finally { await set({ shared_picks: false, max_content_rating: "PG" }); }`);

  await check("nothing starts by itself around a restricted pick", `
    let before = 0;
    on((path) => {
      if (/\\/items\\/\\d+\\/before$/.test(path)) { before++; return json({ clips: [] }); }
      return null;
    });
    const playing = () => document.querySelector(".player video");
    const play = async (audience) => {
      await choices();
      kind("movie");
      document.querySelector('input[name="pick-audience"][value="' + audience + '"]').click();
      await pressButton("Find something");
      const b = cards().map((c) => c.querySelector(".btn-primary")).find((x) => x.innerText.trim() === "Play");
      if (!b) return "no film to play from its start";
      before = 0;
      b.click();
      await until(playing);
      return location.hash.split("?")[1] + " " + before;
    };
    await choices();
    document.querySelector('input[name="pick-audience"][value="kids"]').click();
    await pressButton("Find something");
    for (const c of cards()) {
      const { content_rating } = await api("/items/" + c.dataset.item), chip = c.querySelector(".chip");
      if (!chip || chip.innerText !== content_rating) return "a title rated " + content_rating + " shows " + (chip ? chip.innerText : "no rating");
    }
    const kids = await play("kids"), solo = await play("solo");
    if (kids !== "start=0&just=1 0") return "a film for kids started with " + kids;
    if (solo !== "start=0 1") return "control: a film for one started with " + solo;

    let show, first;
    for (const lib of (await api("/libraries")).libraries.filter((l) => l.kind === "show")) {
      for (const it of (await api("/libraries/" + lib.id + "/items")).items) {
        const season = (await api("/items/" + it.id + "/children")).items[0];
        const eps = season ? (await api("/items/" + season.id + "/children")).items : [];
        if (!first && eps.length > 1) { show = it.id; first = eps[0].id; }
      }
    }
    if (!first) return "no show with a second episode";
    const ends = async (query) => {
      await at("#/", () => document.querySelector(".picks-entry"));
      await at("#/play/" + first + query, playing);
      playing().dispatchEvent(new Event("ended"));
      const box = await until(() => document.querySelector(".up-next"));
      return box ? box.innerText : "no Up next";
    };
    const waits = await ends("?start=0&just=1");
    if (!waits.includes("does not start by itself") || waits.includes("starts in")) return "after an episode for kids: " + waits;
    [...document.querySelectorAll(".up-next button")].find((b) => b.innerText.includes("Play next")).click();
    await until(() => !location.hash.includes("/" + first + "?"));
    if (!location.hash.endsWith("?just=1")) return "the next episode, asked for, forgot the rule: " + location.hash;
    const counts = await ends("?start=0");
    if (!counts.includes("starts in")) return "control: after an ordinary episode: " + counts;

    // The title's own page keeps to it.
    await at("#/item/" + show + "?just=1", () => document.querySelector(".hero .btn-primary") && document.querySelector(".ep-play"));
    document.querySelector(".hero .btn-primary").click();
    await until(playing);
    if (!location.hash.endsWith("just=1")) return "Play on the page of a restricted pick leads to " + location.hash;

    // And to the episode picked, not the show's next one by the caller's rules alone.
    await choices();
    kind("episode");
    document.querySelector('input[name="pick-audience"][value="family"]').click();
    await pressButton("Find something");
    const card = cards()[0], own = card.dataset.item;
    card.querySelector(".btn-primary").click();
    await until(playing);
    const picked = location.hash.match(/play\\/(\\d+)/)[1], other = String(first) === picked ? show : first;
    await at("#/", () => document.querySelector(".picks-entry"));
    await at("#/picks", () => cards().length);
    on((path, method, body, go) => (path === "/items/" + own ? go().then((r) => r.json()).then((it) => json({ ...it, next_episode: { ...it.next_episode, id: Number(other) } })) : null));
    document.querySelector('.pick[data-item="' + own + '"] [aria-label^="Details"]').click();
    await until(() => document.querySelector(".hero .btn-primary"));
    document.querySelector(".hero .btn-primary").click();
    await until(playing);
    if (!location.hash.startsWith("#/play/" + picked + "?")) return "picked episode " + picked + ", but Play on its page leads to " + location.hash;`);

  await check("choices that arrive for a page left before", `
    await choices();
    const held = gate(), asked = [];
    let n = 0;
    const some = (people) => json({ genres: [], decades: [], people, sharing: null });
    const ana = { id: 987654, name: "Ana", kid: false, color: "#008F11", avatar_url: null };
    on((path, method, body) => {
      if (path === "/picks/options") return n++ === 0 ? held.p.then(() => some([])) : some([ana]);
      if (path !== "/picks") return null;
      asked.push(body.with);
      return json({ seed: 1, relaxed: [], more: false, restricted: true, picks: [], empty: "nothing", message: "Nothing." });
    });
    await at("#/", () => document.querySelector(".picks-entry"));
    location.hash = "#/picks";
    await until(() => n === 1);
    await at("#/", () => document.querySelector(".picks-entry"));
    await at("#/picks", () => document.querySelector(".pick-people input"));
    document.querySelector(".pick-people input").click();
    held.open();
    await sleep(300);
    if (!document.querySelector(".pick-people input").checked) return "the person is no longer checked";
    await pressButton("Find something");
    if (String(asked) !== "987654") return "asked with " + JSON.stringify(asked) + ", though Ana is checked";`);

  await check("an answer overtaken by another", `
    await choices();
    const held = gate();
    let n = 0;
    on((path, method, body, go) => (path === "/picks" && n++ === 0 ? held.p.then(go) : null));
    button("Find something").click();
    await sleep(100);
    await choices();
    document.querySelector('input[name="pick-mood"][value="nostalgic"]').click();
    await pressButton("Find something");
    const want = [String(shown()), lead()];
    held.open();
    await sleep(600);
    const got = [String(await back()), lead()];
    if (!want[0] || got.join() !== want.join()) return "came back to " + got + ", not " + want;`);

  await check("a title dismissed while others are asked for", `
    await choices();
    await pressButton("Find something");
    const out = async (then) => {
      const held = gate(), id = shown()[0];
      on((path, method, body, go) => (method === "PUT" && path.startsWith("/picks/dismissed/") ? held.p.then(go) : null));
      cards()[0].querySelector('[aria-label^="Not this"]').click();
      await pressButton(then);
      const now = String(shown());
      held.open();
      await sleep(500);
      off();
      const kept = then === "Show me others" ? String(await back()) : now;
      await api("/picks/dismissed/" + id, { method: "DELETE" });
      return kept === now ? "" : then + " showed " + now + ", and coming back " + kept;
    };
    return (await out("Show me others")) || (await out("Change choices"));`);

  await check("a film begun since", `
    const { capabilities } = await import("/js/caps.js");
    await choices();
    // Long enough that two fifths of it is a place to resume from (10 s).
    const film = async (c) => {
      const it = await api("/items/" + c.dataset.item);
      return it.kind === "movie" && it.versions[0].duration_ms > 30000 && c.querySelector(".btn-primary").innerText.trim() === "Play";
    };
    let card;
    await pressButton("Find something");
    for (let i = 0; i < 20 && !card; i++) {
      for (const c of cards()) if (!card && (await film(c))) card = c;
      if (!card && button("Show me others")) await pressButton("Show me others");
    }
    if (!card) return "no film to begin";
    const id = Number(card.dataset.item);
    const dur = (await api("/items/" + id)).versions[0].duration_ms;
    const sess = await api("/playback/sessions", { method: "POST", body: { item_id: id, capabilities: capabilities() } });
    for (const [type, position_ms] of [["start", 0], ["stop", Math.round(dur * 0.4)]]) await api("/playback/sessions/" + sess.session_id + "/events", { method: "POST", body: { type, position_ms, duration_ms: dur } });
    try {
      await back();
      const b = document.querySelector('.pick[data-item="' + id + '"] .btn-primary');
      if (!b) return "the film is gone from the picks";
      if (b.innerText.trim() !== "Resume") return "its button says " + b.innerText;
      b.click();
      await until(() => document.querySelector(".player video"));
      if (location.hash.includes("start=")) return "Resume starts at " + location.hash;
    } finally { await at("#/", () => document.querySelector(".picks-entry")); await api("/items/" + id + "/progress", { method: "DELETE" }); }`);

  await check("Home with no rows", `
    on((path) => (path === "/home" ? json({ rows: [] }) : null));
    await at("#/picks", () => document.querySelector(".picks h1"));
    await at("#/", () => document.querySelector(".home .empty"));
    if (!document.querySelector(".picks-entry")) return "there is no way in";`);

  await check("sharing pressed twice", `
    await choices();
    const box = () => [...document.querySelectorAll(".pick-foot label")].find((l) => l.innerText.includes("include me")).querySelector("input");
    const held = gate();
    on((path, method, body, go) => (path === "/me/shared-picks" ? held.p.then(go) : null));
    const was = box().checked;
    box().focus();
    box().click();
    box().click();
    if (!box().disabled) return "it can be changed again before the first change is saved";
    held.open();
    await until(() => !box().disabled);
    if (box().checked === was || document.activeElement !== box()) return "after saving: " + box().checked + ", focus on " + document.activeElement.tagName;
    if ((await api("/picks/options")).sharing.on === was) return "the server has it the other way";
    box().click();
    await until(() => !box().disabled);
    if ((await api("/picks/options")).sharing.on !== was) return "it did not go back";`);

  await check("sharing on its way while the page is drawn again", `
    await choices();
    const box = () => [...document.querySelectorAll(".pick-foot label")].find((l) => l.innerText.includes("include me")).querySelector("input");
    const held = gate(), was = box().checked;
    let sent = 0;
    on((path, method, body, go) => (path === "/me/shared-picks" && ++sent ? held.p.then(go) : null));
    box().click();
    await pressButton("Find something");
    await answered(() => button("Change choices").click());
    if (box().checked === was || !box().disabled) return "drawn again: checked " + box().checked + ", disabled " + box().disabled;
    box().click();
    held.open();
    await until(() => !box().disabled);
    if (box().checked === was || sent !== 1) return "after saving: " + box().checked + ", writes " + sent;
    // Refused, it goes back, on the page drawn since too.
    const no = gate();
    on((path) => (path === "/me/shared-picks" ? no.p.then(() => new Response('{"message":"Not now."}', { status: 500, headers: { "Content-Type": "application/json" } })) : null));
    box().click();
    await pressButton("Find something");
    await answered(() => button("Change choices").click());
    no.open();
    await until(() => !box().disabled);
    if (box().checked === was) return "after a refusal it shows what was not saved";
    off();
    box().click();
    await until(() => !box().disabled);
    if ((await api("/picks/options")).sharing.on !== was) return "it did not go back";`);

  await check("a very large library", `
    await choices();
    const asked = [];
    let id = 1000000;
    on((path, method, body) => {
      if (path !== "/picks") return null;
      asked.push(body.exclude.length);
      return json({ seed: 1, relaxed: [], more: true, restricted: false, picks: Array.from({ length: 400 }, () => ({ item: { id: ++id, title: "Sample", kind: "movie", watch: {} }, episode: null,
        content_rating: null, genres: [], reasons: [], confidence: "low" })) });
    });
    await pressButton("Find something");
    for (let i = 0; i < 6 && button("Show me others"); i++) await pressButton("Show me others");
    if (String(asked) !== "0,400,800") return "asked with this many left out: " + asked;
    if (!button("Start again")) return "no Start again";
    await pressButton("Start again");
    if (asked.at(-1) !== 0) return "Start again left out " + asked.at(-1);
    off();
    await pressButton("Change choices");`);

  await s("Emulation.setDeviceMetricsOverride", { width: 390, height: 844, deviceScaleFactor: 2, mobile: true });
  await check("the buttons above the music player", `
    await choices();
    document.body.classList.add("has-music-bar");
    await sleep(100);
    const bar = parseFloat(getComputedStyle(document.body).getPropertyValue("--music-bar-h"));
    const free = document.getElementById("tabbar").getBoundingClientRect().top - bar;
    const bottom = document.querySelector(".pick-form .pick-go").getBoundingClientRect().bottom;
    const scrolls = document.documentElement.scrollHeight > innerHeight + 200;
    document.body.classList.remove("has-music-bar");
    if (!scrolls || !bar) return "nothing to scroll or no player height, so this proves nothing";
    if (bottom > free + 1) return "they end at " + bottom + ", and the player begins at " + free;`);
  await s("Emulation.clearDeviceMetricsOverride");
}
