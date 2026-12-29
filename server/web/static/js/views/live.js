// IPTV: the channels the viewer may watch with what is on now and next
// (GET /live/channels), and a player that pulls one (POST .../watch). Safari
// plays VCRX's HLS playlist natively; every other browser plays the same pull
// as one fragmented MP4 (stream.mp4), so no HLS library is needed. Up and
// Down, or Page Up and Page Down, change channel; Escape goes back.

import { api, ApiError } from "../api.js";
import { h, errorBox } from "../dom.js";
import { isSafari } from "../caps.js";
import { groupsOf } from "../guide.js";
import { Favourites, groupBar } from "../favourites.js";
import { go } from "../app.js";

export const NO_CHANNELS = "No channels. An admin adds an IPTV provider in Settings, IPTV, and grants IPTV in Settings, Users.";

export const logoUrl = (c) => `/api/v1/live/channels/${c.id}/logo`;

export function timeOfDay(ms) {
  return new Date(ms).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
}

// The share of a programme already shown, 0 to 1.
function progress(p, now) {
  return Math.min(1, Math.max(0, (now - p.start) / (p.stop - p.start)));
}

function channelRow(c, now) {
  const on = c.now;
  return h("a", { class: "live-row", href: `#/live/${c.id}`, onclick: openingPlayer, "data-name": `${c.number || ""} ${c.name} ${on ? on.title : ""}`.toLowerCase() },
    h("span", { class: "live-num" }, c.number || ""),
    c.has_logo ? h("img", { class: "live-logo", src: logoUrl(c), alt: "", loading: "lazy" }) : h("span", { class: "live-logo none" }, c.name.slice(0, 2)),
    h("span", { class: "live-name" }, c.name),
    h("span", { class: "live-now" },
      on ? [h("span", { class: "live-title" }, on.title, on.episode ? h("span", { class: "live-ep" }, " " + on.episode) : null),
        h("span", { class: "live-bar" }, h("span", { style: { width: `${Math.round(progress(on, now) * 100)}%` } }))]
        : h("span", { class: "live-title dim" }, "No guide")),
    h("span", { class: "live-next" }, c.next ? [h("span", { class: "dim" }, timeOfDay(c.next.start) + " "), c.next.title] : ""));
}

export async function liveView({ params }) {
  let address = location.hash;
  const favourites = new Favourites(turned);
  const [data, recent] = await Promise.all([api("/live/channels"), recentIds(), favourites.load()]);
  let channels = data.channels || [];
  if (!channels.length) {
    return { el: h("div", { class: "empty" }, NO_CHANNELS), title: "IPTV" };
  }
  let groups = [];
  let group = { id: params.get("group") };
  let shown = []; // the channels listed, in order
  const items = new Map(); // channel id to its line: the link, then the star
  const list = h("div", { class: "live-list" });
  const filter = h("input", { type: "search", class: "live-filter", placeholder: "Filter channels", "aria-label": "Filter channels" });
  const count = h("span", { class: "count" });
  const bar = groupBar((g) => {
    group = g;
    show();
  }, (key) => {
    const first = list.querySelector("a");
    if (key !== "down" || !first) return false;
    first.focus();
    return true;
  });

  function line(c) {
    if (!items.has(c.id)) items.set(c.id, h("div", { class: "live-item" }, channelRow(c, Date.now()), favourites.star(c)));
    const item = items.get(c.id);
    item.firstChild.setAttribute("href", `#/live/${c.id}` + (group.id === "all" ? "" : `?list=${encodeURIComponent(group.id)}`));
    return item;
  }

  function show() {
    groups = groupsOf(channels, favourites.ids, recent);
    group = groups.find((g) => g.id === group.id) || groups[0];
    // Kept in the address, so Back from a channel returns to the group; but not in another page's.
    const now = "#" + listHref(group.id);
    if (now !== address && location.hash === address) history.replaceState(history.state, "", address = now);
    bar.draw(groups, group);
    const q = filter.value.trim().toLowerCase();
    shown = group.channels.filter((c) => !q || line(c).firstChild.dataset.name.includes(q));
    list.replaceChildren(...shown.map(line));
    count.textContent = q ? `${shown.length} of ${group.channels.length} channels` : `${group.channels.length} channels`;
  }

  // turned: a star was pressed, or put back. Off in Favorites, its line goes,
  // and the keyboard moves to the next one, else the one before, else the groups.
  function turned(id) {
    const focused = items.get(id)?.contains(document.activeElement);
    const at = shown.findIndex((c) => c.id === id);
    const beside = shown[at + 1] || shown[at - 1];
    show();
    if (!focused) return;
    if (shown.some((c) => c.id === id)) items.get(id).lastChild.focus();
    else if (beside && shown.includes(beside)) items.get(beside.id).lastChild.focus();
    else bar.focus();
  }

  filter.addEventListener("input", show);
  show();
  const el = h("div", { class: "live-page" }, h("div", { class: "toolbar" }, h("h1", {}, "IPTV"), h("a", { class: "btn btn-small", href: "#/live/guide" }, "Guide"), filter, count), bar.el, list);
  // What is on now changes; refresh the lines every minute while it is open.
  const timer = setInterval(async () => {
    try {
      const fresh = new Map(((await api("/live/channels")).channels || []).map((c) => [c.id, c]));
      const known = favourites.known;
      if (!known) await favourites.load();
      const t = Date.now();
      channels = channels.map((c) => fresh.get(c.id) || c);
      for (const [id, item] of items) {
        const c = fresh.get(id);
        if (!c) continue;
        const focused = item.firstChild === document.activeElement;
        item.firstChild.replaceWith(channelRow(c, t));
        if (!known && favourites.known) item.append(favourites.star(c));
        line(c);
        if (focused) item.firstChild.focus({ preventScroll: true });
      }
      if (known !== favourites.known) show();
    } catch (e) { /* the next minute tries again */ }
  }, 60000);
  return { el, title: "IPTV", cleanup: () => clearInterval(timer) };
}

const listHref = (group) => "/live" + (group && group !== "all" ? `?group=${encodeURIComponent(group)}` : "");

// recentIds are the channels this person watched last. Without them the page
// only lacks a group.
export const recentIds = () => api("/live/recent").then((d) => (d.channels || []).map((c) => c.id), () => []);

// The guide and the list say that the next player opens on top of them, so that
// its Back goes back to them. A new entry in the history instead would leave the
// player under the page, and the browser's Back would play the channel again.
let opening = false; // a player, by the page under it
export const openingPlayer = () => { opening = true; };

export async function livePlayerView({ match, params }) {
  const id = Number(match[1]);
  // Back goes where the channel was opened from, in the same group: the guide,
  // on this channel, or the list.
  const group = params.get("guide");
  const home = group ? `/live/guide?channel=${id}&group=${encodeURIComponent(group)}` : listHref(params.get("list"));
  if (opening) history.replaceState({ under: true }, "");
  opening = false;
  const channels = (await api("/live/channels")).channels || [];
  const idx = channels.findIndex((c) => c.id === id);
  if (idx < 0) throw new ApiError(404, "not_found", "No such channel.");
  const c = channels[idx];
  const video = h("video", { autoplay: "", playsinline: "", controls: "" });
  const status = h("div", { class: "status", hidden: "" });
  const title = h("span", { class: "ptitle" }, `${c.number ? c.number + "  " : ""}${c.name}${c.now ? "  ·  " + c.now.title : ""}`);
  const back = h("a", { class: "btn", href: "#" + home, "aria-label": group ? "Back to the guide" : "Back to the channels" }, "Back");
  const step = (d) => {
    const next = channels[(idx + d + channels.length) % channels.length];
    replace(`/live/${next.id}` + (String(params) && `?${params}`));
  };
  // In the place of this page in the history, however often the channel changes.
  const replace = (to) => {
    history.replaceState(history.state, "", "#" + to);
    go(to);
  };
  const leave = (e) => {
    if (e) e.preventDefault();
    if (history.state?.under) history.back();
    else replace(home);
  };
  back.addEventListener("click", leave);
  // By either Back, the guide opens on the channel watched last.
  const onPop = () => {
    if (group && location.hash.startsWith("#/live/guide")) history.replaceState(history.state, "", "#" + home);
  };
  const up = h("button", { class: "btn", type: "button", title: "Channel up (Up arrow)" }, "Ch +");
  const down = h("button", { class: "btn", type: "button", title: "Channel down (Down arrow)" }, "Ch −");
  up.addEventListener("click", () => step(1));
  down.addEventListener("click", () => step(-1));
  const el = h("div", { class: "player live-player" }, h("div", { class: "top" }, back, title, down, up), video, status);

  const say = (msg) => { status.textContent = msg; status.hidden = !msg; };
  say("Tuning…");
  let alive = true;
  try {
    const w = await api(`/live/channels/${id}/watch`, { method: "POST" });
    if (!alive) return { el };
    video.src = isSafari() ? w.playlist : w.playlist.replace(/index\.m3u8$/, "stream.mp4");
    video.addEventListener("playing", () => say(""), { once: true });
    video.addEventListener("error", () => say("The channel stopped playing. Press Up or Down to try another."));
  } catch (err) {
    const busy = err instanceof ApiError && err.code === "streams_busy";
    el.replaceChildren(el.firstChild, errorBox(busy ? "All streams in use" : "This channel will not play", err.message || "Try another channel.",
      h("a", { class: "btn", href: "#" + home, onclick: leave }, group ? "Guide" : "Channels")));
  }
  const onKey = (e) => {
    if (e.target instanceof HTMLInputElement) return;
    if (e.key === "ArrowUp" || e.key === "PageUp") { e.preventDefault(); step(1); }
    else if (e.key === "ArrowDown" || e.key === "PageDown") { e.preventDefault(); step(-1); }
    else if (e.key === "Escape") leave();
  };
  document.addEventListener("keydown", onKey);
  window.addEventListener("popstate", onPop);
  return {
    el, title: c.name,
    cleanup: () => {
      alive = false;
      document.removeEventListener("keydown", onKey);
      window.removeEventListener("popstate", onPop);
      // Stop downloading at once; the server stops the pull a minute after the last request.
      video.removeAttribute("src");
      video.load();
    },
  };
}
