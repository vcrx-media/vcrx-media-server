// The phone remote's connection to the server: the paired TVs, commands to
// them, and moving playback between a TV and this browser. The page is
// views/remote.js and the protocol docs/REMOTE-CONTROL.md.

import { api, ApiError } from "./api.js";
import { h, icon, toast } from "./dom.js";
import { go } from "./app.js";

const COMMAND_MS = 5000; // a press older than this is dropped, not sent late
const OPEN_MS = 20000; // how long a TV has to start a title
const SILENT_MS = 30000; // the server says something every 10 s

// Expiry times and positions go by the server's clock. An event held up on its
// way carries an old time, so while a stream is open the clock only ever moves
// forward. A new stream may be to a server whose clock was set.
let clockOffset = 0, streaming = false;
export const serverNow = () => Date.now() + clockOffset;
const setClock = (now) => {
  const said = now - Date.now();
  clockOffset = streaming ? Math.max(clockOffset, said) : said;
};

export async function pairedTVs(signal) {
  const out = await api("/remote/devices", { signal });
  setClock(out.now);
  return out.devices;
}

// watchTVs calls onDevices with the whole list now and after every change, and
// onLive with whether the connection is up. It returns a function that stops.
export function watchTVs(onDevices, onLive) {
  let source = null, timer = 0, silence = 0, wait = 1000, stopped = false;
  const heard = (e) => {
    const data = JSON.parse(e.data);
    setClock(data.now);
    streaming = true;
    wait = 1000;
    onLive(true);
    clearTimeout(silence);
    silence = setTimeout(lost, SILENT_MS);
    return data;
  };
  const connect = () => {
    clearTimeout(timer);
    clearTimeout(silence);
    if (source) source.close();
    streaming = false;
    source = new EventSource("/api/v1/remote/events");
    source.addEventListener("devices", (e) => onDevices(heard(e).devices));
    source.addEventListener("ping", heard);
    source.onerror = lost;
    silence = setTimeout(lost, SILENT_MS);
  };
  // An event source cannot say why it failed, so an ordinary request goes
  // first: a sign-in that has ended is dealt with there like on any page.
  const retry = () => pairedTVs().then(() => { if (!stopped) connect(); }, lost);
  function lost() {
    if (stopped) return;
    source.close();
    streaming = false;
    clearTimeout(silence);
    clearTimeout(timer);
    onLive(false);
    timer = setTimeout(retry, wait * (1 + Math.random() / 2));
    wait = Math.min(wait * 2, 30000);
  }
  // A phone cuts connections of a page out of sight: look again at once.
  const wake = () => {
    if (document.visibilityState !== "visible") return;
    wait = 1000;
    connect();
  };
  document.addEventListener("visibilitychange", wake);
  window.addEventListener("online", wake);
  connect();
  return () => {
    stopped = true;
    streaming = false;
    clearTimeout(timer);
    clearTimeout(silence);
    source.close();
    document.removeEventListener("visibilitychange", wake);
    window.removeEventListener("online", wake);
  };
}

// stamp names a command and says when it is too old. crypto.randomUUID is
// missing on a plain http address, which is how most homes open VCRX.
const stamp = (ms) => ({ id: [...crypto.getRandomValues(new Uint32Array(4))].map((n) => n.toString(16).padStart(8, "0")).join(""), expires_at: serverNow() + ms });

// post sends a body until the server has answered it or it is too old. The
// server refuses a second copy, so a copy it already has means it arrived. For
// a title being opened that is not enough: whether it plays is then unknown,
// and nothing may stop here on a guess.
async function post(path, body, signalMs, mustAnswer = false, only) {
  for (let again = false; ; again = true) {
    try {
      return await api(path, { method: "POST", body, only, signal: AbortSignal.timeout(signalMs) });
    } catch (e) {
      if (again && e.code === "duplicate_command") {
        if (mustAnswer) throw new ApiError(504, "answer_lost", "The connection dropped before the TV answered.");
        return null;
      }
      if (e instanceof ApiError || serverNow() + 500 > body.expires_at) throw e;
      await new Promise((r) => setTimeout(r, 500));
    }
  }
}

// Presses for one TV go one after another, which is what keeps their order.
const queues = new Map();

export function command(tv, fields) {
  const body = { ...stamp(COMMAND_MS), ...fields };
  const send = () => post(`/remote/devices/${tv}/commands`, body, COMMAND_MS);
  const sent = (queues.get(tv) || Promise.resolve()).then(send);
  queues.set(tv, sent.catch(() => {}));
  return sent;
}

// openOn starts a title on a TV and resolves once it plays there. Without a
// position the TV resumes where its own profile left the title.
// Only a 204 says that it plays, and what plays here stops on that word.
function openOn(tv, itemId, positionMs, justThis) {
  return post(`/remote/devices/${tv}/commands`, { ...stamp(OPEN_MS), type: "open", item_id: itemId, position_ms: positionMs, just_this: justThis || undefined }, OPEN_MS + 5000, true, 204);
}

// moveTo moves playback from one TV to another. The server stops the first
// only once the second plays. Its own limits (20 s for the second TV, 3 s for the
// stop) end before the one here. An error for which answerLost is true says
// nothing about the move: it may have been made in part.
export function moveTo(from, playbackId, to) {
  return post(`/remote/devices/${from}/transfer`, { ...stamp(OPEN_MS), playback_id: playbackId, to }, OPEN_MS + 5000, true);
}

export const answerLost = (e) => !(e instanceof ApiError) || e.code === "answer_lost";

// positionOf is where a TV's playback is now, from its last report.
export function positionOf(playback) {
  if (!playback || playback.position_ms == null) return null;
  const ran = playback.state === "playing" ? Math.max(0, serverNow() - playback.position_at) : 0;
  return Math.min(playback.position_ms + ran, playback.duration_ms || Infinity);
}

// Moving a TV's playback here: the player opens at the TV's position, and the
// TV is stopped only when the picture has started here (startedHere, which the
// player calls). Leaving the player before that leaves the TV playing.
let taking = null;

// What the page shows may be from before the connection was lost, so the server
// is asked first. here tells whether the viewer is still on the page by then.
// Resolves false when the TV no longer plays this.
export async function playHere(tv, playbackId, here) {
  const now = (await pairedTVs(AbortSignal.timeout(5000))).find((d) => d.id === tv);
  if (!here()) return true;
  const p = now && now.playback;
  if (!p || p.id !== playbackId || !p.item || !now.can.includes("stop")) return false;
  taking = { tv, playbackId, item: p.item.id };
  go(`/play/${p.item.id}?start=${Math.round(positionOf(p))}&before=done${p.just_this ? "&just=1" : ""}`);
  return true;
}

export function startedHere(itemId) {
  const t = taking;
  taking = null;
  if (!t || t.item !== itemId) return;
  command(t.tv, { type: "stop", playback_id: t.playbackId }).catch((e) => {
    // A TV the server cannot reach may be playing on: only this answer says that it is over there.
    if (e.code !== "playback_ended") toast("The TV could not be stopped. It may still be playing.");
  });
}

// notStartedHere forgets the move: a later play of the title is no move, and
// must not stop the TV.
export function notStartedHere(itemId) { if (taking && taking.item === itemId) taking = null; }

// choose shows a short list to pick from and resolves with the value picked,
// or null. options are [value, label, note, icon].
export function choose(title, options) {
  return new Promise((resolve) => {
    const before = document.activeElement;
    const close = (v) => {
      backdrop.remove();
      window.removeEventListener("keydown", onKey, true);
      window.removeEventListener("hashchange", dismiss);
      if (before && before.isConnected) before.focus();
      resolve(v);
    };
    const dismiss = () => close(null);
    const buttons = options.map(([v, label, note, pic]) => h("button", { class: "choice", type: "button", onclick: () => close(v) },
      icon(pic || "tv"), h("span", {}, label, note ? h("small", { class: "faint" }, note) : null)));
    const cancel = h("button", { class: "btn btn-small", type: "button", onclick: dismiss }, "Cancel");
    const backdrop = h("div", { class: "shortcuts-backdrop" },
      h("div", { class: "shortcuts chooser", role: "dialog", "aria-modal": "true", "aria-label": title },
        h("h2", {}, title), buttons, h("div", { class: "shortcuts-foot" }, cancel)));
    backdrop.addEventListener("click", (e) => { if (e.target === backdrop) dismiss(); });
    // Before the page's own keys, so Escape does not also leave the player.
    const onKey = (e) => {
      e.stopPropagation();
      if (e.key === "Escape") dismiss();
      if (e.key !== "Tab") return;
      const all = [...buttons, cancel];
      const i = all.indexOf(document.activeElement);
      e.preventDefault();
      all[(i + (e.shiftKey ? all.length - 1 : 1)) % all.length].focus();
    };
    window.addEventListener("keydown", onKey, true);
    window.addEventListener("hashchange", dismiss);
    document.body.append(backdrop);
    (buttons[0] || cancel).focus();
  });
}

// playOnTV sends a title to a TV, asking which when there are several, and
// resolves true once it plays there. What plays here goes on meanwhile, so a
// player gives where, which is asked for its position only when the title is
// sent, and answers null when it plays that title no longer. justThis: the TV
// too starts nothing by itself after it (justThis in views/player.js).
export async function playOnTV(item, justThis, where = () => undefined) {
  // Nothing outside the player shows in full screen: not the list of TVs, nor
  // what is said about it.
  if (document.fullscreenElement) await document.exitFullscreen().catch(() => {});
  try {
    const all = await pairedTVs();
    if (where() === null) return false;
    if (!all.length) {
      // Asked, because going there ends what plays here.
      if (await choose("No TV is paired yet", [["pair", "Pair a TV", "On the Phone remote page"]])) go("/remote");
      return false;
    }
    const ready = all.filter((d) => d.can.includes("open"));
    if (!ready.length) {
      toast("No paired TV is on. Open VCRX on the TV.");
      return false;
    }
    const id = ready.length === 1 ? ready[0].id : await choose("Play on", ready.map((d) => [d.id, d.name, d.profile]));
    if (!id) return false;
    const name = ready.find((d) => d.id === id).name;
    const at = where();
    if (at === null) return false;
    toast(`Starting on ${name}`);
    await openOn(id, item.id, at, justThis);
    toast(`Playing on ${name}`);
    return true;
  } catch (e) {
    toast(e instanceof ApiError ? e.message : "Could not reach the server.");
    return false;
  }
}
