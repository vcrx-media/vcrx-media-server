// "What should we watch?": say as much or as little as you like, and the
// server picks a few titles from the library, each with why (POST /picks).
// This page only asks and shows; docs/RECOMMENDATIONS.md has the rules.

import { api, artUrl } from "../api.js";
import { h, icon, toast, errorBox, fadeImg, placeholderArt, runtime, episodeCode, skeleton } from "../dom.js";
import { go, state } from "../app.js";
import { avatar } from "./profiles.js";
import { playPath } from "./player.js";

const MOODS = [["", "Any mood"], ["funny", "Funny"], ["relaxing", "Relaxing"], ["exciting", "Exciting"], ["emotional", "Emotional"],
  ["suspenseful", "Suspenseful"], ["thought_provoking", "Thought-provoking"], ["nostalgic", "Nostalgic"]];
const AUDIENCES = [["", "Anyone"], ["solo", "Just me"], ["two", "Two people"], ["family", "Family"], ["friends", "Friends"], ["kids", "Kids"]];
const TIMES = [["0", "Any length"], ["30", "Under 30 min"], ["60", "Under 60 min"], ["90", "Under 90 min"], ["120", "Under 2 hours"]];
const KINDS = [["", "Movies and TV"], ["movie", "Movies"], ["episode", "TV episodes"]];
const SEEN = [["", "Seen or not"], ["unwatched", "Not watched by me"], ["again", "Watch again"]];
const RATINGS = [["0", "Any rating"], ["6", "6 or higher"], ["7", "7 or higher"], ["8", "8 or higher"]];

// The server takes at most this many titles to leave out.
const MAX_EXCLUDE = 1000;

// turn is the question asked last: an answer to an earlier one, or to one asked
// before the page was left, is dropped.
const fresh = (user) => ({
  user, answer: null, shown: [], turn: 0,
  want: { mood: "", audience: "", max_minutes: 0, kind: "", seen: "", genre: "", decade: 0, min_rating: 0, hide_recent: true, unfinished: false, with: [] },
});

// The choices and the last answer, so that coming back from a title finds the
// same picks. Another profile starts afresh.
let kept = fresh(0);

// The sharing choice on its way to the server, which the options must not overtake.
let saving = Promise.resolve();

export async function picksView() {
  if (kept.user !== state.me.id) kept = fresh(state.me.id);
  const mine = kept, turn = ++kept.turn;
  const page = h("div", { class: "picks" });
  const view = { el: page, title: "What should we watch?" };
  await saving;
  // Read again on each visit: someone may have stopped sharing.
  const options = await api("/picks/options");
  if (mine !== kept || turn !== mine.turn) return view; // left since: the choices are a later visit's
  const people = new Set(options.people.map((p) => p.id));
  if (kept.want.with.some((id) => !people.has(id))) {
    kept.want.with = kept.want.with.filter((id) => people.has(id));
    if (kept.answer) toast("Someone you picked is not sharing picks any more. Choose who is watching again.");
    kept.answer = null;
  }
  const redraw = () => (kept.answer ? drawPicks(page, options, redraw) : drawChoices(page, options, redraw));
  await showKept(page, redraw);
  return view;
}

// showKept asks the server about the picks kept from before, then shows them:
// what someone here may see, and how far they have watched, may have changed.
// Without an answer they stay hidden.
async function showKept(page, redraw) {
  const { answer, turn, want } = kept;
  if (answer && answer.picks.length) {
    try {
      const now = await api("/picks", { method: "POST", body: { ...want, seed: answer.seed, only: answer.picks.map((p) => p.item.id) } });
      if (turn !== kept.turn) return;
      Object.assign(answer, { picks: now.picks, restricted: now.restricted, message: now.message });
    } catch (e) {
      if (turn === kept.turn) trouble(page, "Could not check your picks", e, () => showKept(page, redraw), redraw);
      return;
    }
  }
  redraw();
}

// trouble says what went wrong, with a way to try again and one back to the choices.
function trouble(page, what, e, retry, redraw) {
  const again = h("div", { class: "actions" },
    h("button", { class: "btn", type: "button", onclick: retry }, "Try again"),
    h("button", { class: "btn", type: "button", onclick: () => { kept.answer = null; redraw(); } }, "Change choices"));
  page.replaceChildren(errorBox(what, e.status ? e.message : "The server did not answer.", again));
  if (page.isConnected) again.firstChild.focus();
}

// chips is one question with one answer: radio buttons, so arrow keys move
// between them.
function chips(name, legend, choices, value, onPick) {
  return h("fieldset", { class: "pick-group" }, h("legend", {}, legend),
    h("div", { class: "pick-chips" }, choices.map(([v, text]) => {
      const input = h("input", { type: "radio", name: `pick-${name}`, value: v, checked: String(value) === v });
      input.addEventListener("change", () => onPick(v));
      return h("label", { class: "pick-chip" }, input, h("span", {}, text));
    })));
}

function select(label, choices, value, onPick) {
  const el = h("select", { "aria-label": label }, choices.map(([v, text]) => h("option", { value: v, selected: String(value) === v }, text)));
  el.addEventListener("change", () => onPick(el.value));
  return el;
}

function check(text, on, onChange, extra) {
  const box = h("input", { type: "checkbox", checked: on });
  box.addEventListener("change", () => onChange(box.checked, box));
  return h("label", { class: "check" }, box, extra || null, text);
}

const decade = (d) => `${d}s`;

function drawChoices(page, options, redraw) {
  const w = kept.want;
  const ask = (surprise) => find(page, options, redraw, surprise);
  const form = h("form", { class: "pick-form" },
    chips("mood", "Mood", MOODS, w.mood === "surprise" ? "" : w.mood, (v) => { w.mood = v; }),
    chips("audience", "Who is it for?", AUDIENCES, w.audience, (v) => { w.audience = v; }),
    chips("time", "Time", TIMES, w.max_minutes, (v) => { w.max_minutes = Number(v); }),
    options.people.length ? h("fieldset", { class: "pick-group" }, h("legend", {}, "Who else is watching?"),
      h("div", { class: "pick-people" }, options.people.map((p) => check(p.name, w.with.includes(p.id), (on) => {
        w.with = on ? [...w.with, p.id] : w.with.filter((id) => id !== p.id);
      }, avatar(p, "avatar avatar-small")))),
      h("p", { class: "muted pick-hint" }, "Every pick will be open to each of you. Nobody sees what anyone else has watched.")) : null,
    h("details", { class: "pick-more", open: !!(w.kind || w.seen || w.genre || w.decade || w.min_rating || w.unfinished || !w.hide_recent) },
      h("summary", {}, "More choices"),
      h("div", { class: "pick-selects" },
        select("Movies or TV", KINDS, w.kind, (v) => { w.kind = v; }),
        select("Watched before", SEEN, w.seen, (v) => { w.seen = v; }),
        select("Genre", [["", "Any genre"], ...options.genres.map((g) => [g, g])], w.genre, (v) => { w.genre = v; }),
        select("Decade", [["0", "Any year"], ...options.decades.map((d) => [String(d), decade(d)])], w.decade, (v) => { w.decade = Number(v); }),
        select("Lowest rating", RATINGS, w.min_rating, (v) => { w.min_rating = Number(v); })),
      h("div", { class: "checks" },
        check("Hide what I watched in the last 30 days", w.hide_recent, (on) => { w.hide_recent = on; }),
        check("Continue a series or show I started", w.unfinished, (on) => { w.unfinished = on; }))),
    h("div", { class: "actions pick-go" },
      h("button", { class: "btn btn-primary btn-large", type: "submit" }, icon("search"), "Find something"),
      h("button", { class: "btn btn-glass btn-large", type: "button", onclick: () => ask(true) }, icon("star"), "Surprise me")));
  form.addEventListener("submit", (e) => {
    e.preventDefault();
    ask(false);
  });
  page.replaceChildren(
    h("h1", { tabindex: "-1" }, "What should we watch?"),
    h("p", { class: "muted pick-lead" }, "A few titles from your own library. Choose what matters tonight, or nothing at all."),
    form, footer(options, redraw));
}

// footer holds what is not about tonight: being included by others, and the
// titles dismissed before.
function footer(options, redraw) {
  const list = h("div", {});
  const dismissed = h("button", { class: "btn btn-small", type: "button" }, "Dismissed titles");
  dismissed.addEventListener("click", async () => {
    dismissed.disabled = true;
    await drawDismissed(list);
    dismissed.disabled = false;
  });
  let sharing = null;
  const share = options.sharing;
  if (share && share.can_change) {
    // One change at a time, so that the last one made is the one that stays. The
    // page may be drawn again meanwhile: share has what is on its way (next) and
    // the box on the page now.
    sharing = check("Let others in the household include me", share.next ?? share.on, async (on, box) => {
      const focused = document.activeElement === box;
      share.next = on;
      box.disabled = true;
      let saved;
      saving = new Promise((r) => { saved = r; });
      try {
        await api("/me/shared-picks", { method: "PUT", body: { shared: on } });
        share.on = on;
        toast(on ? "Others can include you now" : "Others can no longer include you");
      } catch (e) {
        toast(e.message);
      }
      saved();
      share.next = null;
      share.box.checked = share.on;
      share.box.disabled = false;
      if (focused && share.box === box) box.focus();
    });
    share.box = sharing.querySelector("input");
    share.box.disabled = share.next != null;
  }
  return h("div", { class: "pick-foot" }, sharing,
    sharing ? h("p", { class: "muted pick-hint" }, "They get titles you may both open. They never see what you have watched.") : null,
    h("p", {}, dismissed), list);
}

async function drawDismissed(list) {
  let items;
  try {
    items = (await api("/picks/dismissed")).items || [];
  } catch (e) {
    toast(e.message);
    return;
  }
  if (!items.length) {
    list.replaceChildren(h("p", { class: "muted", role: "status" }, "You have not dismissed anything."));
    return;
  }
  const rows = h("ul", { class: "pick-dismissed" }, items.map((it) => {
    const back = h("button", { class: "btn btn-small", type: "button", "aria-label": `Take back ${it.title}` }, "Take back");
    const row = h("li", {}, h("a", { href: `#/item/${it.id}` }, it.title), h("span", { class: "muted" }, it.year ? String(it.year) : ""), back);
    back.addEventListener("click", async () => {
      if (!(await setDismissed(it.id, false))) return;
      const next = row.nextElementSibling || row.previousElementSibling;
      row.remove();
      if (next) next.querySelector("button").focus();
      else drawDismissed(list);
    });
    return row;
  }));
  list.replaceChildren(rows);
}

async function setDismissed(id, on) {
  try {
    await api(`/picks/dismissed/${id}`, { method: on ? "PUT" : "DELETE" });
    return true;
  } catch (e) {
    toast(e.message);
    return false;
  }
}

// find asks the server. "others" keeps the seed and leaves out what was shown,
// so a title never comes back; a new question starts with a new shuffle.
async function find(page, options, redraw, surprise, others = false) {
  const w = kept.want;
  if (!others) {
    // Surprise me asks for any mood, and Find something never keeps it.
    w.mood = surprise ? "surprise" : w.mood === "surprise" ? "" : w.mood;
    kept.shown = [];
  }
  const mine = kept, turn = ++kept.turn;
  page.replaceChildren(skeleton("/picks"));
  try {
    const answer = await api("/picks", { method: "POST", body: { ...w, exclude: mine.shown, seed: others ? mine.answer.seed : null } });
    if (mine !== kept || turn !== mine.turn) return;
    mine.answer = answer;
    mine.shown = [...mine.shown, ...answer.picks.map((p) => p.item.id)];
  } catch (e) {
    if (mine === kept && turn === mine.turn) trouble(page, "Could not pick anything", e, () => find(page, options, redraw, surprise, others), redraw);
    return;
  }
  if (!page.isConnected) return;
  redraw();
  window.scrollTo(0, 0);
  page.querySelector("h1").focus({ preventScroll: true });
}

// summary is what was asked, in the words of the choices.
function summary(options) {
  const w = kept.want;
  const word = (choices, v) => (v ? (choices.find(([c]) => c === String(v)) || [])[1] : null);
  const names = options.people.filter((p) => w.with.includes(p.id)).map((p) => p.name);
  return [w.mood === "surprise" ? "Surprise me" : word(MOODS, w.mood), word(AUDIENCES, w.audience), names.length ? `With ${names.join(", ")}` : null,
    word(TIMES, w.max_minutes), word(KINDS, w.kind), word(SEEN, w.seen), w.genre, w.decade ? decade(w.decade) : null,
    w.min_rating ? `Rated ${word(RATINGS, w.min_rating)}` : null, w.unfinished ? "Something I started" : null].filter(Boolean).join(" · ") || "Anything";
}

function drawPicks(page, options, redraw) {
  const a = kept.answer;
  const change = h("button", { class: "btn", type: "button" }, "Change choices");
  change.addEventListener("click", () => {
    kept.answer = null;
    redraw();
    window.scrollTo(0, 0);
    page.querySelector("h1").focus({ preventScroll: true });
  });
  const startAgain = h("button", { class: "btn", type: "button", onclick: () => find(page, options, redraw, kept.want.mood === "surprise") }, icon("restart"), "Start again");
  const others = h("button", { class: "btn btn-primary btn-large", type: "button", onclick: () => find(page, options, redraw, false, true) }, "Show me others");
  // Leaving out fewer than were shown would bring the first ones back.
  const full = a.more && kept.shown.length > MAX_EXCLUDE;
  const more = a.more && !full;
  const ranOut = a.empty === "ran_out" || full || (a.picks.length > 0 && !a.more);
  page.replaceChildren(...[
    h("h1", { tabindex: "-1" }, a.picks.length ? "How about these?" : "What should we watch?"),
    h("p", { class: "muted pick-lead" }, summary(options)),
    a.relaxed.length ? h("div", { class: "pick-note", role: "status" }, a.relaxed.map((r) => h("p", {}, r.text))) : null,
    a.message ? h("p", { class: "pick-note", role: "status" }, a.message) : null,
    h("div", { class: "pick-list" }, a.picks.map((p) => pickCard(p, a))),
    ranOut && a.picks.length ? h("p", { class: "muted" }, full ? `You have been shown ${kept.shown.length} titles. Start again to see more.` : "That is everything that fits.") : null,
    h("div", { class: "actions pick-go" }, more ? others : ranOut ? startAgain : null, change),
  ].filter(Boolean));
}

function pickCard(pick, answer) {
  const it = pick.item, ep = pick.episode, play = ep || it;
  const w = play.watch || {};
  const resume = w.position_ms > 0 && !w.played;
  const code = ep ? episodeCode(ep) : "";
  // A restricted pick carries that on to its page and the player: see justThis.
  // So does its episode: the show's own next one goes by the caller's rules alone.
  const page = `/item/${it.id}${answer.restricted ? `?just=1${ep ? `&episode=${ep.id}` : ""}` : ""}`;
  // Wide art where there is some, else the poster over its own blur.
  const art = h("a", { class: "pick-art", href: `#${page}`, tabindex: "-1", "aria-hidden": "true" });
  const poster = () => {
    const src = artUrl(it.id, "poster", 480);
    art.append(h("span", { class: "pick-blur from-poster" }, fadeImg(src)), fadeImg(src, { onFail: () => art.replaceChildren(placeholderArt(it.title)) }));
    art.classList.add("is-poster");
  };
  if (it.has_backdrop) art.append(fadeImg(artUrl(it.id, "backdrop", 960), { onFail: () => art.append(placeholderArt(it.title)) }));
  else if (it.has_poster) poster();
  else art.append(placeholderArt(it.title));

  const dismiss = h("button", { class: "btn", type: "button", "aria-label": `Not this: ${it.title}`, title: "Keep it out of your picks" }, icon("close"), "Not this");
  const card = h("article", { class: "pick", "data-item": it.id, "aria-label": it.title }, art,
    h("div", { class: "pick-body" },
      h("h2", {}, it.title),
      h("div", { class: "chips" }, it.year ? h("span", {}, String(it.year)) : null,
        pick.content_rating ? h("span", { class: "chip" }, pick.content_rating) : null,
        play.runtime_ms ? h("span", {}, runtime(play.runtime_ms)) : null,
        pick.genres.length ? h("span", {}, pick.genres.slice(0, 3).join(", ")) : null),
      ep ? h("p", { class: "pick-episode" }, `${code} ${ep.title}`.trim()) : null,
      h("ul", { class: "pick-reasons", "aria-label": "Why this one" }, pick.reasons.map((r) => h("li", {}, icon("check"), r.text))),
      pick.overview ? h("p", { class: "pick-overview" }, pick.overview) : null,
      h("div", { class: "actions" },
        h("button", { class: "btn btn-primary", type: "button", "aria-label": `${resume ? "Resume" : "Play"} ${it.title} ${code}`.trim(),
          onclick: () => go(playPath(play.id, resume ? {} : { start: "0" }, answer.restricted)) }, icon("play"), `${resume ? "Resume" : "Play"} ${code}`.trim()),
        h("a", { class: "btn", href: `#${page}`, "aria-label": `Details: ${it.title}` }, icon("info"), "Details"), dismiss)));
  dismiss.addEventListener("click", async () => {
    dismiss.disabled = true;
    const ok = await setDismissed(it.id, true);
    dismiss.disabled = false;
    if (!ok) return;
    // Its own answer leaves it out too. Another may be on the page by now.
    const at = answer.picks.indexOf(pick);
    if (at >= 0) answer.picks.splice(at, 1);
    const undo = h("button", { class: "btn btn-small", type: "button", "aria-label": `Undo dismissing ${it.title}` }, "Undo");
    const gone = h("div", { class: "pick pick-gone", role: "status" }, h("p", {}, `${it.title} will not be picked for you again.`), undo);
    undo.addEventListener("click", async () => {
      if (!(await setDismissed(it.id, false))) return;
      if (at >= 0) answer.picks.splice(at, 0, pick);
      gone.replaceWith(card);
      dismiss.focus();
    });
    card.replaceWith(gone);
    undo.focus();
  });
  return card;
}
