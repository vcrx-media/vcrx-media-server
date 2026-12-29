// The IPTV guide: channels down the side, time across the top, from the half
// hour that is on now to 14 days ahead. The rules (keys, blocks, groups, what to
// read) are in ../guide.js, the same as the TV app's. The page scrolls one box
// and draws only the rows and hours near what is on screen, so a guide of
// thousands of channels is no heavier than a small one.
//
// The keyboard has one stop in the grid and moves a marker over it. Scrolling by
// hand leaves the marker where it was; the next key brings it back into view.

import { api } from "../api.js";
import { h, loadBar } from "../dom.js";
import { Favourites, groupBar } from "../favourites.js";
import { NO_CHANNELS, logoUrl, openingPlayer, recentIds, timeOfDay } from "./live.js";
import { AHEAD, CHUNK, SLOT, GuideCache, action, dayName, focused, groupsOf, lit, move, settle, slot, startsDay } from "../guide.js";

const KEYS = { ArrowUp: "up", ArrowDown: "down", ArrowLeft: "left", ArrowRight: "right", PageUp: "pageup", PageDown: "pagedown", Home: "now" };
// How long the page rests before it reads what is near, so a fast scroll asks for little.
const REST_MS = 200;
// Rows drawn above and below the screen.
const SPARE_ROWS = 4;

const labelOf = (c) => (c.number ? `${c.number}  ${c.name}` : c.name);

export async function guideView({ params }) {
  const favourites = new Favourites(turned);
  const [list, recent] = await Promise.all([api("/live/channels"), recentIds(), favourites.load()]);
  const all = list.channels || [];
  if (!all.length) return { el: h("div", { class: "empty" }, NO_CHANNELS), title: "Guide" };

  let groups = groupsOf(all, favourites.ids, recent);
  const cache = new GuideCache();
  const opened = Number(params.get("channel"));
  // The player may have gone on to a channel outside the group: then all of them.
  let group = groups.find((g) => g.id === params.get("group") && (!opened || g.channels.some((c) => c.id === opened))) || groups[0];
  let now = Date.now();
  let origin = slot(now); // the time at the left end
  const startRow = group.channels.findIndex((c) => c.id === opened);
  let cursor = settle({ row: startRow, at: now }, group.channels.length, now);
  let size = null; // {slot, row, col, head} in pixels, once the page is laid out
  const drawn = new Map(); // row number to its element

  const line = (row, from, to) => (group.channels[row] ? cache.line(group.channels[row].id, from, to) : []);

  // ---- The page

  const info = h("div", { class: "guide-info" });
  const failed = h("p", { class: "guide-failed muted", role: "status" });
  const bar = groupBar(choose, (key) => {
    if (key === "down") grid.focus({ preventScroll: true });
    else if (key === "escape") location.hash = "/live";
    else return false;
    return true;
  });
  const corner = h("div", { class: "guide-corner" });
  const ticks = h("div", { class: "guide-ticks" });
  const nowLine = h("div", { class: "guide-now" });
  const marker = h("div", { class: "guide-marker" });
  const body = h("div", { class: "guide-body", role: "presentation" }, nowLine, marker);
  const grid = h("div", { class: "guide-grid", role: "grid", tabindex: "0", "aria-label": "Guide" },
    h("div", { class: "guide-head", "aria-hidden": "true" }, corner, ticks), body);
  const button = (text, key, label) => h("button", { class: "btn btn-small", type: "button", "aria-label": label, onclick: () => jump(key) }, text);
  const el = h("div", { class: "live-page guide-page" },
    h("div", { class: "toolbar" }, h("h1", {}, "Guide"),
      button("− Day", "dayback", "A day earlier"), button("Now", "now"), button("+ Day", "dayforward", "A day later"),
      h("a", { class: "btn btn-small", href: "#/live" }, "Channels")),
    bar.el, info, failed, grid);

  // ---- Where things are

  const limit = () => origin + AHEAD + SLOT; // the right end: nothing is drawn or read past it
  const x = (ms) => ((ms - origin) / SLOT) * size.slot;
  const view = () => origin + (grid.scrollLeft / size.slot) * SLOT;
  const span = () => ((grid.clientWidth - size.col) / size.slot) * SLOT;
  const rows = () => Math.max(1, Math.floor((grid.clientHeight - size.head) / size.row));

  function measure() {
    if (!grid.clientWidth) return;
    const first = !size;
    const at = first ? 0 : view();
    const top = first ? cursor.row : grid.scrollTop / size.row;
    const px = (name) => parseFloat(getComputedStyle(grid).getPropertyValue(name));
    size = { slot: px("--guide-slot"), row: px("--guide-row"), col: px("--guide-col"), head: px("--guide-head") };
    layOut();
    // Turning a phone changes the sizes: the same channel and time stay.
    grid.scrollTop = top * size.row;
    if (!first) grid.scrollLeft = x(at);
    if (first) {
      grid.focus({ preventScroll: true });
      read();
    } else rest();
    draw();
  }

  function layOut() {
    for (const row of drawn.values()) row.remove();
    drawn.clear();
    ticks.hours = null;
    grid.firstChild.style.width = body.style.width = `${size.col + x(limit())}px`;
    body.style.height = `${group.channels.length * size.row}px`;
    grid.setAttribute("aria-rowcount", group.channels.length);
  }

  // ---- Drawing

  function draw() {
    if (!size) return;
    // The hours drawn: this screen's width and one either side, in whole
    // screens, so a small scroll draws nothing new.
    const width = Math.ceil(span() / SLOT) * SLOT;
    const screen = Math.floor((view() - origin) / width);
    const from = origin + Math.max(0, screen - 1) * width;
    const to = Math.min(limit(), origin + (screen + 2) * width);
    const hours = `${from}-${to}`; // both ends: from the first screen to the second only the right one moves
    const top = Math.floor(grid.scrollTop / size.row);
    const first = Math.max(0, top - SPARE_ROWS);
    const end = Math.min(group.channels.length, top + rows() + 1 + SPARE_ROWS);
    for (const [i, row] of drawn) {
      if (i >= first && i < end) continue;
      row.remove();
      drawn.delete(i);
    }
    for (let i = first; i < end; i++) {
      let row = drawn.get(i);
      if (!row) {
        row = channelRow(i);
        drawn.set(i, row);
        body.append(row);
      }
      if (row.hours !== hours) fillRow(row, i, from, to);
      row.hours = hours;
    }
    if (ticks.hours !== hours) drawTicks(from, to);
    ticks.hours = hours;
    const edge = view();
    corner.textContent = dayName(edge, now);
    for (const row of drawn.values()) {
      for (const cell of row.cells) cell.classList.toggle("early", !!cell.block.program && cell.block.program.start < edge && cell.block.stop > edge);
    }
    nowLine.style.left = `${size.col + x(now)}px`;
    mark();
  }

  function channelRow(i) {
    const c = group.channels[i];
    const row = h("div", { class: "guide-row", role: "row", "aria-rowindex": i + 1, style: { top: `${i * size.row}px` } },
      h("div", { class: "guide-channel", role: "rowheader" },
        h("a", { tabindex: "-1", href: watchHref(c), title: labelOf(c), onclick: remember.bind(null, c) },
          c.has_logo ? h("img", { src: logoUrl(c), alt: "", loading: "lazy" }) : null,
          h("span", { class: "guide-num" }, c.number || ""), h("span", { class: "guide-name" }, c.name)),
        favourites.star(c, { tabindex: "-1" })));
    row.cells = [];
    return row;
  }

  function fillRow(row, i, from, to) {
    for (const cell of row.cells) cell.remove();
    row.cells = line(i, from, to).map((b) => {
      const wide = x(b.stop) - x(b.start);
      const title = blockTitle(b);
      const cell = h("div", {
        class: `guide-cell ${b.kind}`, role: "gridcell", id: `guide-${i}-${b.start}`,
        "aria-label": [title || "Loading", b.program ? times(b.program) : ""].filter(Boolean).join(", "),
        style: { left: `${size.col + x(b.start)}px`, width: `${wide}px` },
      }, wide > 28 && title ? h("span", {}, title) : null); // a sliver has no room for a word
      cell.block = b;
      cell.row = i;
      return cell;
    });
    row.append(...row.cells);
  }

  function drawTicks(from, to) {
    const out = [];
    for (let t = from; t < to; t += SLOT) {
      out.push(h("span", { style: { left: `${size.col + x(t)}px` } }, t !== origin && startsDay(t) ? h("b", {}, dayName(t, now) + " ") : null, timeOfDay(t)));
    }
    ticks.replaceChildren(...out);
  }

  const times = (p) => `${dayName(p.start, now)} ${timeOfDay(p.start)} to ${timeOfDay(p.stop)}`;
  const blockTitle = (b) => ({ programme: b.program && b.program.title, gap: "No guide", failed: "Could not load. Choose to retry" })[b.kind] || "";

  // mark puts the marker on the cursor's block and describes it above the grid.
  function mark() {
    const c = group.channels[cursor.row];
    const b = focused(cursor, now, line);
    marker.hidden = !b;
    if (b) {
      const [from, to] = lit(b, cursor.at);
      const left = Math.max(0, x(from));
      Object.assign(marker.style, { top: `${cursor.row * size.row}px`, left: `${size.col + left}px`, width: `${x(Math.min(to, limit())) - left}px` });
    }
    const cell = drawn.get(cursor.row)?.cells.find((e) => cursor.at >= e.block.start && cursor.at < e.block.stop);
    body.querySelector(".guide-cell.at")?.classList.remove("at");
    if (cell && b?.program) cell.classList.add("at");
    if (cell) grid.setAttribute("aria-activedescendant", cell.id);
    else grid.removeAttribute("aria-activedescendant");
    const p = b && b.program;
    info.replaceChildren(h("div", { class: "guide-on" }, labelOf(c)), h("h2", {}, b ? blockTitle(b) : ""), p ? facts(p) : "",
      p && p.description ? h("p", { class: "guide-about" }, p.description) : "");
    const ids = group.channels.slice(Math.floor(grid.scrollTop / size.row)).slice(0, rows() + 1).map((ch) => ch.id);
    failed.textContent = cache.anyFailed(ids, view(), view() + span()) ? "Part of the guide did not load. It is tried again shortly." : "";
  }

  const facts = (p) => h("p", { class: "muted" }, [times(p), p.episode, p.sub_title, (p.categories || []).join(", ")].filter(Boolean).join("  ·  "));

  // ---- Reading

  let resting = 0;
  let gone = false;
  function rest() {
    clearTimeout(resting);
    resting = setTimeout(read, REST_MS);
  }

  function read() {
    if (gone || !size) return;
    const ids = group.channels.map((c) => c.id);
    for (const r of cache.wanted(ids, Math.floor(grid.scrollTop / size.row), rows(), view(), span(), Date.now())) {
      if (r.from >= limit()) continue;
      cache.begin(r);
      loadBar.show();
      api(`/live/guide?from=${r.from}&to=${r.from + CHUNK}&channels=${r.channels.join(",")}`)
        .then((d) => cache.loaded(r, new Map((d.channels || []).map((c) => [c.id, c.programs])), Date.now()))
        .catch(() => cache.failed(r, Date.now())) // no answer, or one that broke off (null)
        .finally(() => {
          loadBar.hide();
          if (gone) return;
          for (const [i, row] of drawn) if (r.channels.includes(group.channels[i].id)) row.hours = null;
          draw();
        });
    }
  }

  // ---- Moving

  // reveal scrolls the cursor on to the screen.
  function reveal() {
    const v = view();
    const { row, at } = cursor;
    if (at < v) grid.scrollLeft = x(slot(at));
    else if (at >= v + span()) grid.scrollLeft = x(slot(at) + SLOT) - (grid.clientWidth - size.col);
    const top = row * size.row;
    if (top < grid.scrollTop) grid.scrollTop = top;
    else if (top + size.row > grid.scrollTop + grid.clientHeight - size.head) grid.scrollTop = top + size.row - (grid.clientHeight - size.head);
  }

  // inSight says whether the cursor is on the screen, where reveal has nothing to do.
  function inSight() {
    const v = view();
    const top = cursor.row * size.row - grid.scrollTop;
    return cursor.at >= v && cursor.at < v + span() && top >= -1 && top + size.row <= grid.clientHeight - size.head + 1;
  }

  // jump goes a day on or back, or to now, from the cursor or from what is on
  // screen when it has been scrolled away.
  function jump(key) {
    const v = view();
    const from = cursor.at >= v && cursor.at < v + span() ? cursor.at : Math.max(v, now);
    cursor = move({ ...cursor, at: from }, key, group.channels.length, rows(), now, line);
    grid.scrollLeft = x(slot(cursor.at));
    draw();
  }

  function choose(g) {
    const same = group.channels[cursor.row].id;
    group = g;
    cursor = { ...cursor, row: Math.max(0, g.channels.findIndex((c) => c.id === same)) };
    layOut();
    grid.scrollTop = cursor.row * size.row;
    bar.draw(groups, group);
    draw();
    rest();
  }

  // turned: a star was pressed, or put back. The groups change, and in Favorites
  // so do the rows: the cursor stays on its channel, or takes the next one's row.
  // Scrolled away from it, the grid stays where it is.
  function turned() {
    const seen = inSight();
    const same = group.channels[cursor.row].id;
    const was = group;
    groups = groupsOf(all, favourites.ids, recent);
    group = groups.find((g) => g.id === was.id) || groups[0];
    bar.draw(groups, group);
    if (grid.contains(document.activeElement)) grid.focus({ preventScroll: true });
    if (group.id === "favourites" || group.id !== was.id) {
      const row = group.channels.findIndex((c) => c.id === same);
      cursor = settle({ ...cursor, row: row < 0 ? cursor.row : row }, group.channels.length, now);
      layOut();
      if (seen) reveal();
      rest();
    }
    draw();
  }

  const watchHref = (c) => `#/live/${c.id}?guide=${encodeURIComponent(group.id)}`;
  // Back returns to this channel in this group.
  const remember = (c) => {
    history.replaceState(history.state, "", guideHref(c.id, group.id));
    openingPlayer();
  };

  function act(c, b) {
    const what = action(b, now);
    if (what === "watch") {
      remember(c);
      location.hash = watchHref(c);
    } else if (what === "retry") {
      cache.retry();
      read();
    } else if (what === "details") details(c, b.program);
  }

  function details(c, p) {
    const dialog = h("dialog", { class: "guide-details", "aria-label": p.title },
      h("div", { class: "guide-on" }, labelOf(c)), h("h2", {}, p.title), facts(p), p.description ? h("p", {}, p.description) : null,
      h("div", { class: "actions" },
        h("a", { class: "btn btn-primary", href: watchHref(c), onclick: remember.bind(null, c) }, "Watch channel now"),
        h("button", { class: "btn", type: "button", onclick: () => dialog.close() }, "Close")));
    dialog.addEventListener("click", (e) => { if (e.target === dialog) dialog.close(); });
    dialog.addEventListener("close", () => dialog.remove());
    el.append(dialog);
    dialog.showModal();
  }

  grid.addEventListener("scroll", () => {
    requestAnimationFrame(draw);
    rest();
  }, { passive: true });
  grid.addEventListener("click", (e) => {
    const cell = e.target.closest(".guide-cell");
    if (!cell) return;
    const b = cell.block;
    now = Date.now();
    const at = b.program ? b.start : view() + ((e.clientX - grid.getBoundingClientRect().left - size.col) / size.slot) * SLOT;
    cursor = settle({ row: cell.row, at }, group.channels.length, now);
    mark();
    act(group.channels[cell.row], b);
  });
  grid.addEventListener("keydown", (e) => {
    if (e.ctrlKey || e.metaKey || e.altKey) return;
    let key = KEYS[e.key];
    if (e.shiftKey && key) key = { left: "dayback", right: "dayforward" }[key];
    if (e.key === "Escape") location.hash = "/live";
    else if (e.key === "f" || e.key === "F") {
      if (!e.repeat) {
        reveal(); // the channel it acts on
        favourites.toggle(group.channels[cursor.row]);
      }
    } else if (e.key === "Enter" || e.key === " ") {
      if (!e.repeat) {
        now = Date.now(); // what is on at the press, not at the last tick
        cursor = settle(cursor, group.channels.length, now);
        act(group.channels[cursor.row], focused(cursor, now, line));
      }
    } else if (!key) return;
    else if (key === "now" || key.startsWith("day")) jump(key);
    else {
      const next = move(cursor, key, group.channels.length, rows(), now, line);
      if (next) {
        cursor = next;
        reveal();
        draw();
      } else bar.focus();
    }
    e.preventDefault();
    e.stopPropagation(); // Space would also pause the music
  });

  // The now line moves, what has ended drops off the left end, and old reads
  // are renewed; at once when the page is looked at again.
  const tick = () => {
    if (!size || document.hidden) return;
    now = Date.now();
    cursor = settle(cursor, group.channels.length, now);
    if (slot(now) !== origin) {
      const at = Math.max(view(), slot(now));
      origin = slot(now);
      layOut();
      grid.scrollLeft = x(at);
    }
    draw();
    read();
  };
  const timer = setInterval(tick, 30000);
  document.addEventListener("visibilitychange", tick);
  const resized = new ResizeObserver(measure);
  resized.observe(grid);
  bar.draw(groups, group);

  return {
    el, title: "Guide",
    cleanup: () => {
      gone = true;
      clearInterval(timer);
      clearTimeout(resting);
      document.removeEventListener("visibilitychange", tick);
      resized.disconnect();
    },
  };
}

// guideHref is the guide opened on a channel, in a group.
export const guideHref = (channel, group) => `#/live/guide?channel=${channel}&group=${encodeURIComponent(group)}`;
