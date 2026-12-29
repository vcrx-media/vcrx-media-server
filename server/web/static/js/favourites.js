// Each person's favourite channels, for the IPTV page and its guide: the list,
// the star that adds and removes one, and the bar of channel groups. The rules
// are the TV app's (FavouriteWrites.kt and LiveRows.kt).

import { api } from "./api.js";
import { h, icon, toast } from "./dom.js";

// Favourites is the signed-in person's own list. known is false until it has
// been read, and then no star is drawn: a star must not say what is not known.
export class Favourites {
  // changed(id) is called after a channel's stars on the page have turned, on a
  // press and when the server refuses one.
  constructor(changed) {
    this.changed = changed;
    this.ids = new Set();
    this.known = false;
    this.wanted = new Map(); // channel to what it should be, while a write is on its way
    this.edits = 0;
  }

  // load reads the list. An answer that may predate a press is left alone.
  async load() {
    const edits = this.edits;
    const idle = !this.wanted.size;
    try {
      const ids = ((await api("/live/favourites")).channels || []).map((c) => c.id);
      if (!idle || edits !== this.edits || this.wanted.size) return;
      this.ids = new Set(ids);
      this.known = true;
    } catch { /* what was known stays */ }
  }

  has(id) { return this.ids.has(id); }

  put(id, on) {
    if (on) this.ids.add(id);
    else this.ids.delete(id);
    for (const el of document.querySelectorAll(`.live-star[data-channel="${id}"]`)) this.paint(el, on);
    this.changed(id);
  }

  // toggle turns the star at once and tells the server: one write per channel at
  // a time, and presses made meanwhile fold into the newest. When that one fails,
  // the star goes back to what the server confirmed last.
  async toggle(c) {
    if (!this.known) return;
    const on = !this.has(c.id);
    const busy = this.wanted.has(c.id);
    this.edits++;
    this.wanted.set(c.id, on);
    this.put(c.id, on);
    toast(on ? `${c.name} is in Favorites.` : `${c.name} is no longer in Favorites.`);
    if (busy) return;
    let stored = !on;
    for (;;) {
      const want = this.wanted.get(c.id);
      let failed = null;
      try {
        await api(`/live/channels/${c.id}/favourite`, { method: want ? "PUT" : "DELETE" });
        stored = want;
      } catch (e) { failed = e; }
      if (this.wanted.get(c.id) !== want) continue;
      this.wanted.delete(c.id);
      if (failed && stored !== want) {
        this.put(c.id, stored);
        toast(`${c.name} could not be ${want ? "added to" : "taken off"} Favorites. ${failed.message || ""}`.trim());
      }
      return;
    }
  }

  // star is the button for a channel, or null while the list is not known.
  star(c, attrs = {}) {
    if (!this.known) return null;
    const el = h("button", { class: "live-star", type: "button", "data-channel": c.id, "aria-label": `${c.name} in Favorites`,
      onclick: () => this.toggle(c), ...attrs }, icon("star"));
    this.paint(el, this.has(c.id));
    return el;
  }

  paint(el, on) {
    el.setAttribute("aria-pressed", on ? "true" : "false");
    el.title = on ? "Remove from Favorites" : "Add to Favorites";
  }
}

// groupBar is the bar of channel groups: one Tab stop, Left and Right choose.
// draw(groups, chosen) fills it; choose(group) is called with a new choice, and
// leave(key) with "down" or "escape".
export function groupBar(choose, leave = () => false) {
  let groups = [];
  let chosen = null;
  const el = h("div", { class: "live-groups", role: "radiogroup", "aria-label": "Channels to show" });
  const pick = (g, focus) => {
    choose(g);
    const on = el.querySelector("[aria-checked=true]");
    if (focus) on.focus({ preventScroll: true });
    on.scrollIntoView({ block: "nearest", inline: "center" });
  };
  el.addEventListener("keydown", (e) => {
    const step = { ArrowLeft: -1, ArrowRight: 1 }[e.key];
    if (step) {
      const g = groups[groups.indexOf(chosen) + step];
      if (g) pick(g, true);
    } else if (!leave({ ArrowDown: "down", Escape: "escape" }[e.key])) return;
    e.preventDefault();
  });
  return {
    el,
    focus: () => el.querySelector("[aria-checked=true]").focus(),
    draw(list, on) {
      const focus = el.contains(document.activeElement);
      const at = el.scrollLeft;
      groups = list;
      chosen = on;
      el.replaceChildren(...groups.map((g) => h("button", { class: "live-group", type: "button", role: "radio",
        "aria-checked": g === chosen ? "true" : "false", tabindex: g === chosen ? "0" : "-1", onclick: () => pick(g, true) }, g.title)));
      el.scrollLeft = at;
      if (focus) this.focus();
    },
  };
}
