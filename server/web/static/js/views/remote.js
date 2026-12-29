// #/remote: this phone or browser as a remote for the TVs it is paired with.
// #/remote/pair/<code> is what a TV's QR code opens. The connection and the
// commands are in ../remote.js. The server decides what a TV takes from this
// profile (each TV's can list); the page only draws it.

import { api, artUrl, ApiError } from "../api.js";
import { h, icon, clock, when, toast, episodeCode, fadeImg, errorBox } from "../dom.js";
import { state, go } from "../app.js";
import { watchTVs, command, positionOf, moveTo, answerLost, playHere, choose } from "../remote.js";

// A code as the TV shows it, in two halves, so the two can be compared.
const spaced = (code) => (code.length === 8 ? `${code.slice(0, 4)}-${code.slice(4)}` : code);
// A slider is filled up to its handle.
const fillBar = (bar) => bar.style.setProperty("--at", `${(100 * Number(bar.value)) / (Number(bar.max) || 1)}%`);

const said = (e) => toast(e instanceof ApiError ? e.message : "Could not reach the server.");

function pairForm(value = "") {
  const code = h("input", { name: "code", placeholder: "BCDF-GHJK", maxlength: "12", autocomplete: "off", autocapitalize: "characters",
    spellcheck: "false", "aria-label": "Code on the TV", class: "pair-code-input", value });
  const err = h("p", { class: "form-error", role: "alert" });
  const button = h("button", { class: "btn btn-primary", type: "submit" }, "Pair");
  const form = h("form", { class: "pair-form" }, code, button, err);
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    err.textContent = "";
    if (!code.value.trim()) return code.focus();
    button.disabled = true;
    try {
      const out = await api("/remote/pair", { method: "POST", body: { code: code.value } });
      toast(`Paired with ${out.device.name}`);
      code.value = "";
      lastTV = out.device.id;
      form.dispatchEvent(new Event("paired"));
    } catch (e2) {
      err.textContent = e2 instanceof ApiError ? e2.message : "Could not reach the server.";
    }
    button.disabled = false;
  });
  return form;
}

// The way here is hidden from an invited device, but an address can be typed.
const notHere = () => ({ el: errorBox("Phone remote", "Only an account on this server can control a TV."), title: "Phone remote" });

const HOW = "On the TV, open VCRX, then Settings, then Phone remote. Scan the QR code with this phone, or type the code here.";

// The code is not spent by opening the link, only by pressing Pair, and it
// leaves the address bar once used.
export async function remotePairView({ match }) {
  if (!state.me.remote) return notHere();
  const form = pairForm(spaced(match[1]));
  form.addEventListener("paired", () => location.replace("#/remote"));
  return { el: h("div", { class: "remote" }, h("h1", {}, "Pair with a TV"),
    h("section", { class: "panel" }, h("p", {}, "Check that this is the code on the TV, then press Pair. This device can then control that TV."), form)),
  title: "Pair with a TV" };
}

// fill puts new children in a list only when what they show has changed, so a
// press under way is not lost, and gives the focus back to the same row's button.
function fill(list, shows, children) {
  const want = JSON.stringify(shows);
  if (list.dataset.shows === want) return;
  list.dataset.shows = want;
  const row = list.contains(document.activeElement) && document.activeElement.closest("[data-id]");
  list.replaceChildren(...children());
  const again = row && list.querySelector(`[data-id="${row.dataset.id}"]`);
  if (again) (again.matches("button") ? again : again.querySelector("button")).focus();
}

// The TV shown last, kept while the app is open.
let lastTV = 0;

// A move is under way, also once this page was left: the server finishes it. A
// second one of the same title would leave it playing twice.
let moving = false;

export async function remoteView() {
  if (!state.me.remote) return notHere();
  const root = h("div", { class: "remote" });
  const status = h("p", { class: "remote-status muted", role: "status", hidden: true }, "Reconnecting to the server");
  const tabs = h("div", { class: "remote-tvs", role: "group", "aria-label": "TVs" });
  const stage = h("div", {});
  const manage = h("div", { class: "remote-list" });
  const form = pairForm();
  const paired = h("section", { class: "section" }, h("h2", {}, "Paired TVs"), manage);
  root.append(h("h1", {}, "Phone remote"), status, tabs, stage, paired,
    h("section", { class: "section" }, h("h2", {}, "Pair a TV"), h("p", { class: "muted" }, HOW), form));

  let devices = [], panel = null, up = true;
  let shown = 0; // the first TV shown stays: another that starts to play does not take the remote
  const draw = () => {
    const tv = devices.find((d) => d.id === lastTV) || devices.find((d) => d.id === shown) || devices.find((d) => d.playback) || devices.find((d) => d.online) || devices[0];
    if (tv) shown = tv.id;
    tabs.hidden = devices.length < 2;
    fill(tabs, devices.map((d) => [d.id, d.name, d === tv]), () => devices.map((d) => h("button", { class: "btn btn-small" + (d === tv ? " is-current" : ""),
      type: "button", "data-id": String(d.id), "aria-pressed": String(d === tv), onclick: () => { lastTV = d.id; draw(); } }, d.name)));
    if (!tv) {
      if (panel) panel.stop();
      panel = null;
      stage.replaceChildren(h("p", { class: "muted" }, "No TV is paired with this device yet."));
    } else {
      if (!panel || panel.id !== tv.id) {
        if (panel) panel.stop();
        panel = controls(tv.id);
        stage.replaceChildren(panel.el);
      }
      panel.update(tv, devices);
    }
    // A server that stops says every TV is off, and then nobody can know.
    stage.hidden = !up && !!tv && !tv.online;
    paired.hidden = !devices.length;
    fill(manage, devices.map((d) => [d.id, d.name, d.profile, d.online, up]), () => devices.map((d) => pairedRow(d, up)));
  };
  form.addEventListener("paired", draw);

  let first;
  const ready = new Promise((r) => { first = r; });
  const stop = watchTVs((list) => { devices = list; draw(); first(); },
    (live) => { status.hidden = up = live; draw(); if (!live) first(); });
  await ready;
  return { el: root, title: "Phone remote", cleanup() { stop(); if (panel) panel.stop(); } };
}

function pairedRow(d, up) {
  const remove = h("button", { class: "btn btn-small btn-danger", type: "button", "aria-label": `Remove ${d.name}` }, "Remove");
  remove.addEventListener("click", async () => {
    if (!confirm(`Stop controlling ${d.name}? To control it again, pair again.`)) return;
    try { await api(`/remote/devices/${d.id}`, { method: "DELETE" }); } catch (e) { said(e); }
  });
  return h("div", { class: "remote-row", "data-id": String(d.id) },
    h("div", {}, h("strong", {}, d.name), h("div", { class: "faint" }, [d.profile, d.online ? "On" : up && "Off", `paired ${when(d.paired_at)}`].filter(Boolean).join(" · "))), remove);
}

// controls is the remote for one TV. It is built once and then updated, so a
// report from the TV never takes the focus, a half-typed word or a dragged
// slider away.
function controls(id) {
  let tv = null;
  let dragging = null; // the playback whose position is under the finger
  let held = null; // the position just asked for, shown until the TV reports
  const send = (fields) => command(id, fields).catch(said);
  // Everything done to a playback is meant for the one the viewer had in front
  // of them. A button is that at the press. A slider or a list is held for a
  // while first, and another episode may start meanwhile: what was chosen for
  // the one before is then dropped.
  const current = () => (tv && tv.playback ? tv.playback.id : null);
  const act = (type, more = {}, meant = current()) => {
    if (meant && meant === current()) send({ type, playback_id: meant, ...more });
    else toast("The TV is no longer playing that.");
  };
  const holds = (el) => {
    let seen = null;
    for (const start of ["focus", "pointerdown", "keydown"]) el.addEventListener(start, () => { seen = current(); });
    return () => { const id = seen || current(); seen = null; return id; };
  };
  const button = (name, label, onclick, cls = "") => h("button", { class: `pc-icon ${cls}`, type: "button", "aria-label": label, title: label, onclick }, icon(name));
  const jump = (name, label, secs) => {
    const b = button(name, label, () => act("seek_by", { offset_ms: secs * 1000 }), "pc-skip");
    b.append(h("small", { "aria-hidden": "true" }, String(Math.abs(secs))));
    return b;
  };

  const art = h("div", { class: "remote-art" });
  const title = h("h2", {});
  const sub = h("p", { class: "muted" });
  const now = h("div", { class: "remote-now" }, art, h("div", {}, title, sub));
  const bar = h("input", { type: "range", min: "0", step: "1000", "aria-label": "Position" });
  const at = h("span", {}), left = h("span", {});
  const scrub = h("div", { class: "remote-scrub" }, bar, h("div", { class: "remote-times" }, at, left));

  const back = jump("replay", "Back 10 seconds", -10), fwd = jump("forward", "Forward 30 seconds", 30);
  const main = button("play", "Play", () => act(tv.playback.state === "paused" ? "play" : "pause"), "pc-main");
  const stopBtn = button("stop", "Stop", () => act("stop"));
  const next = button("next", "Next episode", () => act("next"));
  const transport = h("div", { class: "remote-transport" }, stopBtn, back, main, fwd, next);
  const skip = h("button", { class: "btn btn-primary", type: "button", onclick: () => act("skip") });
  const audio = h("select", { "aria-label": "Audio", onchange: () => act("audio", { track_id: audio.value }, audioFor()) });
  const subs = h("select", { "aria-label": "Subtitles", onchange: () => act("subtitle", { track_id: subs.value }, subsFor()) });
  const audioFor = holds(audio), subsFor = holds(subs);
  const move = h("button", { class: "btn", type: "button" }, icon("tv"), "Move to…");
  const options = h("div", { class: "remote-options" }, skip, audio, subs, move);

  const mute = button("volume", "Mute", () => send({ type: "volume", muted: !tv.volume.muted }));
  const level = h("input", { type: "range", min: "0", max: "100", "aria-label": "Volume", oninput: () => fillBar(level), onchange: () => send({ type: "volume", level: Number(level.value), ...(tv.volume.muted ? { muted: false } : {}) }) });
  const volume = h("div", { class: "remote-volume" }, mute, level);

  const key = (k, name, label) => h("button", { class: `pad-${k}`, type: "button", "aria-label": label, onclick: () => send({ type: "key", key: k }) }, name ? icon(name) : "OK");
  const pad = h("div", { class: "remote-pad", role: "group", "aria-label": "Direction pad" },
    key("up", "up", "Up"), key("left", "left", "Left"), key("select", null, "Select"), key("right", "right", "Right"), key("down", "down", "Down"),
    key("back", "back", "Back"), key("home", "home", "Home"));
  const words = h("input", { type: "search", maxlength: "200", placeholder: "Search on the TV", "aria-label": "Search on the TV", autocomplete: "off" });
  const text = h("form", { class: "remote-text" }, words, h("button", { class: "btn", type: "submit" }, "Send"));
  text.addEventListener("submit", (e) => {
    e.preventDefault();
    if (words.value.trim()) send({ type: "text", text: words.value.trim() });
  });
  const el = h("div", { class: "panel remote-panel" }, now, scrub, transport, options, volume, pad, text);

  let others = [];
  // A move ends with a stop here, so a TV that cannot stop cannot be moved from.
  const movable = () => !!(tv && tv.playback && tv.playback.item && tv.can.includes("stop"));
  move.addEventListener("click", async () => {
    const meant = current();
    const to = await choose("Move to", [["here", "This device", "", "phone"], ...others.map((d) => [d.id, d.name, d.profile])]);
    if (!to) return;
    // The TVs went on while the list was open: go by what they do now.
    const gone = () => toast("The TV is no longer playing that.");
    if (!meant || meant !== current() || !movable()) return gone();
    const target = others.find((d) => d.id === to);
    if (to !== "here" && !target) return toast("That TV is not on any more.");
    if (moving) return;
    moving = move.disabled = true;
    try {
      if (to === "here") {
        if (!await playHere(id, meant, () => tv && !document.hidden)) gone();
        return;
      }
      const { name } = target, from = tv.name;
      toast(`Starting on ${name}`);
      const out = await moveTo(id, meant, to);
      toast(out.source_stopped ? `Playing on ${name}` : `Playing on ${name}. ${from} may still be playing.`);
      lastTV = to;
    } catch (e) {
      if (to !== "here" && answerLost(e)) toast("No answer about the move. The title may be playing on both TVs.");
      else said(e);
    } finally { moving = move.disabled = false; }
  });

  const drawTime = () => {
    move.disabled = moving;
    const p = tv && tv.playback;
    if (!p || p.position_ms == null) return;
    if (held && Date.now() > held.until) held = null;
    const drag = dragging === p.id;
    const ms = drag ? Number(bar.value) : held ? held.ms : positionOf(p);
    if (!drag) bar.value = String(ms);
    fillBar(bar);
    at.textContent = clock(ms);
    left.textContent = `-${clock(Math.max(0, p.duration_ms - ms))}`;
    bar.setAttribute("aria-valuetext", `${clock(ms)} of ${clock(p.duration_ms)}`);
  };
  let grabbed = null; // the same, until the slider says where it was let go
  // Taken when the finger comes down: a slider says nothing until it moves, and
  // the next episode may have started by then. A keyboard has only the move.
  bar.addEventListener("pointerdown", () => { dragging = grabbed = current(); });
  bar.addEventListener("input", () => {
    if (!dragging) dragging = grabbed = current();
    drawTime();
  });
  bar.addEventListener("change", () => {
    const ms = Number(bar.value);
    dragging = null;
    if (grabbed === current()) held = { ms, until: Date.now() + 3000 };
    act("seek", { position_ms: ms }, grabbed);
    drawTime();
  });
  // Let go at the value it started from, a slider says nothing more. Waited for,
  // because the change that may come with it uses the value under the finger.
  for (const over of ["pointerup", "pointercancel", "blur"]) bar.addEventListener(over, () => setTimeout(() => { dragging = null; drawTime(); }));
  const timer = setInterval(drawTime, 500);

  let drawn = "";
  const drawNow = (p) => {
    const item = p && p.item;
    title.textContent = !tv.online ? `${tv.name} is off` : !p ? "Nothing is playing" : item ? item.title : "Something is playing";
    sub.textContent = !tv.online ? "Open VCRX on the TV to control it." : item
      ? item.kind === "episode" ? `${item.show_title || ""} ${episodeCode(item)}`.trim() : item.year ? String(item.year) : ""
      : `On ${tv.name}, as ${tv.profile}`;
    // The picture is fetched again only when the title changes.
    const src = !item ? "" : item.kind === "episode" ? item.has_thumb ? artUrl(item.id, "thumb", 480) : item.show_id ? artUrl(item.show_id, "poster", 320) : ""
      : item.has_poster ? artUrl(item.id, "poster", 320) : "";
    if (src === drawn) return;
    drawn = src;
    art.classList.toggle("wide", src.includes("/thumb"));
    art.replaceChildren(...(src ? [fadeImg(src, { lazy: false })] : []));
  };
  const fillTracks = (select, tracks, off) => {
    const want = JSON.stringify(tracks);
    if (select.dataset.tracks !== want) {
      select.dataset.tracks = want;
      select.replaceChildren(...(off ? [h("option", { value: "" }, off)] : []), ...tracks.map((t) => h("option", { value: t.id }, t.label)));
    }
    const on = tracks.find((t) => t.selected);
    select.value = on ? on.id : "";
  };

  return { id, el, stop: () => { clearInterval(timer); tv = null; },
    update(d, all) {
      if (held && d.playback && d.playback.position_at !== (tv && tv.playback && tv.playback.position_at)) held = null;
      tv = d;
      const p = d.playback;
      const can = (c) => d.can.includes(c);
      others = all.filter((x) => x.id !== id && x.can.includes("open"));
      drawNow(p);
      scrub.hidden = !p || p.position_ms == null || !p.duration_ms;
      bar.disabled = !can("seek");
      if (!scrub.hidden) bar.max = String(p.duration_ms);
      transport.hidden = !p;
      back.hidden = fwd.hidden = !can("seek_by");
      stopBtn.hidden = !can("stop");
      next.disabled = !can("next");
      const paused = !!p && p.state === "paused";
      main.hidden = !can(paused ? "play" : "pause");
      if (main.dataset.paused !== String(paused)) {
        main.dataset.paused = String(paused);
        main.replaceChildren(icon(paused ? "play" : "pause"));
        main.setAttribute("aria-label", paused ? "Play" : "Pause");
        main.title = paused ? "Play" : "Pause";
      }
      skip.hidden = !(p && p.skip && can("skip"));
      if (!skip.hidden) skip.textContent = p.skip === "intro" ? "Skip Intro" : "Skip Credits";
      audio.hidden = !(p && can("audio") && p.audio.length > 1);
      if (!audio.hidden) fillTracks(audio, p.audio);
      subs.hidden = !(p && can("subtitle") && p.subtitles.length);
      if (!subs.hidden) fillTracks(subs, p.subtitles, "Subtitles off");
      move.hidden = !movable();
      options.hidden = [skip, audio, subs, move].every((x) => x.hidden);
      volume.hidden = !(d.volume && can("volume"));
      if (!volume.hidden) {
        if (document.activeElement !== level || !level.matches(":active")) level.value = String(d.volume.level);
        fillBar(level);
        const does = d.volume.muted ? "Unmute" : "Mute";
        if (mute.title !== does) {
          mute.replaceChildren(icon(d.volume.muted ? "muted" : "volume"));
          mute.setAttribute("aria-label", does);
          mute.title = does;
        }
      }
      pad.hidden = !can("key");
      text.hidden = !can("text");
      drawTime();
    } };
}

// remotesSection is Settings, Devices for an admin: every pairing on the server.
export function remotesSection() {
  const list = h("div", { class: "remote-list" });
  const draw = async () => {
    try {
      const { remotes } = await api("/admin/remotes");
      list.replaceChildren(...(remotes.length ? remotes.map((r) => {
        const remove = h("button", { class: "btn btn-small btn-danger", type: "button" }, "Remove");
        remove.addEventListener("click", async () => {
          if (!confirm(`Stop ${r.controller} from controlling ${r.tv}?`)) return;
          try { await api(`/admin/remotes/${r.id}`, { method: "DELETE" }); } catch (e) { said(e); }
          draw();
        });
        return h("div", { class: "remote-row", "data-id": String(r.id) }, h("div", {}, h("strong", {}, `${r.controller} controls ${r.tv}`),
          h("div", { class: "faint" }, `${r.controller_user} · TV signed in as ${r.tv_user} · paired ${when(r.paired_at)}`)), remove);
      }) : [h("p", { class: "muted" }, "No phone controls a TV.")]));
    } catch (e) {
      list.replaceChildren(errorBox("Could not load phone remotes", e.message));
    }
  };
  draw();
  return h("section", { class: "section" }, h("h2", {}, "Phone remotes"),
    h("p", { class: "muted" }, "Phones and browsers paired with a TV as its remote. ", h("a", { class: "link", href: "#/remote" }, "Use this device as a remote")), list);
}

// remoteLink is the way to the remote from Settings, Account.
export function remoteLink() {
  if (!state.me || !state.me.remote) return null;
  return h("section", { class: "section" }, h("h2", {}, "Phone remote"),
    h("p", { class: "muted" }, "Control VCRX on a TV from this device: play, pause, search and send titles to it."),
    h("button", { class: "btn", type: "button", onclick: () => go("/remote") }, icon("tv"), "Open the remote"));
}
