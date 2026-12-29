// The IPTV guide's rules: its half hours, the line of blocks beside a channel,
// what the keys and a choice do, which groups there are, and what to read from
// the server. No page here, so web-smoke.mjs tests them on their own. They are
// the TV app's (tv/.../live/Guide.kt and ui/browse/LiveRows.kt): change both.
//
// Times are Unix milliseconds. A block is {start, stop, kind, program}: kind is
// "programme" (program is set), "gap" (nothing in the guide), "loading" or
// "failed". A cursor is {row, at}: a channel, and a time in its line.

export const SLOT = 30 * 60000;
// How far ahead the server keeps a guide.
export const AHEAD = 14 * 24 * 60 * 60000;
// How far either side of the cursor a line is laid out, to find its neighbours.
const REACH = 12 * 60 * 60000;

// slot is the start of the half hour ms is in, by the clock on the wall.
export function slot(ms) {
  const offset = -new Date(ms).getTimezoneOffset() * 60000;
  return Math.floor((ms + offset) / SLOT) * SLOT - offset;
}

const sameDay = (a, b) => new Date(a).toDateString() === new Date(b).toDateString();

// startsDay says whether the half hour at tick is the first of its day.
export const startsDay = (tick) => !sameDay(tick, tick - SLOT);

// shiftDay is the same time by the clock, some days on.
export function shiftDay(ms, days) {
  const d = new Date(ms);
  d.setDate(d.getDate() + days);
  return d.getTime();
}

export function dayName(ms, now) {
  if (sameDay(ms, now)) return "Today";
  if (sameDay(ms, shiftDay(now, 1))) return "Tomorrow";
  return new Date(ms).toLocaleDateString([], { weekday: "short", month: "short", day: "numeric" });
}

// timeline is a channel's programmes one at a time: one listed twice is kept
// once, one that runs past the next one's start ends there, and one with no
// length is dropped.
function timeline(programs) {
  const sorted = programs.filter((p) => p.stop > p.start).sort((a, b) => a.start - b.start || b.stop - a.stop);
  const out = [];
  for (const p of sorted) {
    const last = out[out.length - 1];
    if (last && p.start === last.start) continue;
    if (last && last.stop > p.start) out[out.length - 1] = { ...last, stop: p.start };
    out.push(p);
  }
  return out;
}

// blocks is a channel's line between two times, with no holes. hole(chunk)
// names the time between two programmes in one block of hours.
export function blocks(programs, from, to, hole = () => "gap") {
  const out = [];
  const fill = (a, b) => {
    for (let start = a; start < b;) {
      const stop = Math.min(b, chunkOf(start) + CHUNK);
      const kind = hole(chunkOf(start));
      const last = out[out.length - 1];
      if (last && last.kind === kind && last.stop === start) last.stop = stop;
      else out.push({ start, stop, kind });
      start = stop;
    }
  };
  let at = from;
  for (const p of timeline(programs)) {
    if (p.stop <= at || p.start >= to) continue;
    if (p.start > at) fill(at, p.start);
    const stop = Math.min(p.stop, to);
    out.push({ start: Math.max(p.start, at), stop, kind: "programme", program: p });
    at = stop;
  }
  if (at < to) fill(at, to);
  return out;
}

// focused is the block the cursor is on. line(row, from, to) gives a row's blocks.
export function focused(cursor, now, line) {
  const from = Math.max(slot(now), slot(cursor.at) - REACH);
  return line(cursor.row, from, cursor.at + REACH).find((b) => cursor.at >= b.start && cursor.at < b.stop) || null;
}

// lit is the stretch of a block that shows the cursor: all of a programme, and
// one half hour of a stretch with none, so each press across it shows.
export function lit(block, at) {
  if (block.program) return [block.start, block.stop];
  return [Math.max(block.start, slot(at)), Math.min(block.stop, slot(at) + SLOT)];
}

// action is what choosing a block does: what is on now plays, guide or none.
// What has ended shows its details; the TV app never has it under the cursor.
export function action(block, now) {
  if (!block) return "none";
  if (block.kind === "failed") return "retry";
  if ((block.program || block).start <= now && block.stop > now) return "watch";
  return block.program ? "details" : "none";
}

// settle brings a cursor back inside what there is.
export function settle(cursor, rowCount, now) {
  return {
    row: Math.min(Math.max(0, cursor.row), Math.max(0, rowCount - 1)),
    at: Math.min(Math.max(cursor.at, now), now + AHEAD),
  };
}

// move is the cursor after a key, or null when Up leaves the first channel for
// the groups. Left and Right step from programme to programme, half an hour at
// a time where there is none; Up and Down keep the time. Nothing before now.
export function move(cursor, key, rowCount, rows, now, line) {
  let { row, at } = cursor;
  switch (key) {
    case "up":
      if (row === 0) return null;
      row -= 1;
      break;
    case "down": row += 1; break;
    case "pageup": row -= rows; break;
    case "pagedown": row += rows; break;
    case "dayforward": at = shiftDay(at, 1); break;
    case "dayback": at = shiftDay(at, -1); break;
    case "now": at = now; break;
    case "right": {
      const here = focused(cursor, now, line);
      if (here) at = here.program ? here.stop : Math.min(here.stop, slot(at) + SLOT);
      break;
    }
    case "left": at = leftOf(cursor, now, line); break;
  }
  return settle({ row, at }, rowCount, now);
}

function leftOf(cursor, now, line) {
  const { at } = cursor;
  const here = focused(cursor, now, line);
  if (!here) return at;
  if (!here.program) {
    // Part way into an empty stretch: back to the half hour before, within it.
    const edge = Math.max(here.start, slot(at - 1));
    if (edge < at) return edge;
  }
  if (here.start <= now) return at;
  const before = focused({ ...cursor, at: here.start - 1 }, now, line);
  if (!before) return at;
  return before.program ? before.start : Math.max(before.start, slot(here.start - 1));
}

// groupsOf is the group bar: every channel, Favorites, Recently Watched, then
// the playlist's groups by their lowest channel number, those with no number by
// their lowest id, and last the channels in no group. An empty one is left out.
export function groupsOf(channels, favourites, recent) {
  const byId = new Map(channels.map((c) => [c.id, c]));
  const starred = new Set(favourites);
  const named = new Map();
  for (const c of channels) {
    const name = (c.group || "").trim();
    if (!named.has(name)) named.set(name, []);
    named.get(name).push(c);
  }
  const lowest = (list) => Math.min(...list.map((c) => {
    const n = (c.number || "").trim();
    return n === "" || !Number.isFinite(Number(n)) ? Infinity : Number(n);
  }));
  const lowestId = (list) => Math.min(...list.map((c) => c.id));
  const other = named.get("") || [];
  named.delete("");
  const ordered = [...named].map(([name, list]) => ({ name, list, low: lowest(list) }))
    .sort((a, b) => (a.low === b.low ? (a.low === Infinity ? lowestId(a.list) - lowestId(b.list) : 0) : a.low - b.low));
  return [
    { id: "all", title: "All channels", channels },
    { id: "favourites", title: "Favorites", channels: channels.filter((c) => starred.has(c.id)) },
    { id: "recent", title: "Recently Watched", channels: [...new Set(recent)].map((id) => byId.get(id)).filter(Boolean) },
    ...ordered.map((g) => ({ id: "group:" + g.name, title: g.name, channels: g.list })),
    { id: "group:", title: "Other channels", channels: other },
  ].filter((g) => g.id === "all" || g.channels.length);
}

// The guide is read in blocks of these hours and channels, so only what is near
// the screen is asked for. The server takes up to 100 channels in one read.
export const CHUNK = 6 * 60 * 60000;
export const BLOCK = 20;
// How old a block grows before it is read again.
export const STALE = 15 * 60000;
// How long after a failed read the next is tried by itself.
export const RETRY = 30000;

export const chunkOf = (ms) => Math.floor(ms / CHUNK) * CHUNK;

// GuideCache is the guide as far as it has been read.
export class GuideCache {
  constructor(capacity = 3000) {
    this.capacity = capacity;
    this.entries = new Map(); // "channel:chunk" to {programs, loadedAt, failedAt, pending}
  }

  // wanted lists the reads that make rows top to top + rows of ids, and a
  // screen above and below, known from view to a screen past its end. What is
  // loading, fresh, or failed a moment ago is left alone.
  wanted(ids, top, rows, view, span, now) {
    const first = Math.floor(Math.max(0, top - rows) / BLOCK) * BLOCK;
    const near = ids.slice(first, (Math.floor((top + 2 * rows - 1) / BLOCK) + 1) * BLOCK);
    const out = [];
    for (let from = chunkOf(view); from < view + 2 * span; from += CHUNK) {
      const need = near.filter((id) => this.needs(this.entries.get(`${id}:${from}`), now));
      for (let i = 0; i < need.length; i += BLOCK) out.push({ channels: need.slice(i, i + BLOCK), from });
    }
    return out;
  }

  needs(e, now) {
    if (!e) return true;
    if (e.pending) return false;
    if (e.failedAt) return now - e.failedAt >= RETRY;
    return !e.programs || now - e.loadedAt >= STALE;
  }

  begin(read) {
    for (const id of read.channels) this.entry(id, read.from).pending = true;
  }

  // loaded takes the server's answer: channel id to programmes. A channel that
  // was asked for and is not in it has nothing on.
  loaded(read, answer, now) {
    for (const id of read.channels) {
      const key = `${id}:${read.from}`;
      this.entries.delete(key); // last in, so the last to be dropped
      this.entries.set(key, { programs: answer.get(id) || [], loadedAt: now, failedAt: 0, pending: false });
    }
    for (const [key, e] of this.entries) {
      if (this.entries.size <= this.capacity) break;
      if (!e.pending) this.entries.delete(key);
    }
  }

  // failed notes a read that failed. What was there before stays.
  failed(read, now) {
    for (const id of read.channels) Object.assign(this.entry(id, read.from), { failedAt: now, pending: false });
  }

  retry() {
    for (const e of this.entries.values()) e.failedAt = 0;
  }

  anyFailed(ids, from, to) {
    for (let c = chunkOf(from); c < to; c += CHUNK) {
      if (ids.some((id) => this.entries.get(`${id}:${c}`)?.failedAt)) return true;
    }
    return false;
  }

  line(id, from, to) {
    const programs = [];
    // A programme across two blocks of hours is in both; timeline keeps it once.
    for (let c = chunkOf(from); c < to; c += CHUNK) programs.push(...(this.entries.get(`${id}:${c}`)?.programs || []));
    return blocks(programs, from, to, (c) => {
      const e = this.entries.get(`${id}:${c}`);
      if (e && e.programs) return "gap";
      return e && e.failedAt ? "failed" : "loading";
    });
  }

  entry(id, from) {
    const key = `${id}:${from}`;
    if (!this.entries.has(key)) this.entries.set(key, {});
    return this.entries.get(key);
  }
}
