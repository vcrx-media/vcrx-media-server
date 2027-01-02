// What the menu pill holds and in what order: Home, the films, the shows, any
// other video library, IPTV, music, More, and Search at the end. The TV app has
// the same rules in TopBarPlaces.kt; keep the two in step. No DOM here.

// Film, show and music libraries the pill has room for; the rest go under More.
const MAX_LIBRARIES = 4;
const ORDER = ["movie", "show", "music"];
const STOCK_SHOWS = ["tv", "tv shows", "television", "series"];

const kindOf = (lib) => (ORDER.includes(lib.kind) ? lib.kind : "movie");

// A music or audiobook library has its own pages.
export function libraryHref(lib) {
  if (lib.kind === "music") return `#/music/${lib.id}`;
  if (lib.kind === "audiobook") return `#/audiobooks/${lib.id}`;
  return `#/library/${lib.id}`;
}

// The library's own name, except that a lone show library with a stock name
// reads Shows, as in the TV app.
export function libraryLabel(lib, all) {
  const stock = lib.kind === "show" && STOCK_SHOWS.includes(lib.name.toLowerCase());
  return stock && all.filter((l) => l.kind === "show").length === 1 ? "Shows" : lib.name;
}

// menuPlaces returns { bar, more }, each [{ href, label }]. More holds podcasts,
// the audiobook libraries, Live Music, libraries past MAX_LIBRARIES, Activity
// and Settings. With only one of them it stays in the bar: a More holding one
// thing is a wasted press.
export function menuPlaces(me, libraries) {
  const who = me || {};
  const place = (lib) => ({ href: libraryHref(lib), label: libraryLabel(lib, libraries), kind: kindOf(lib) });
  const places = libraries.filter((l) => l.kind !== "audiobook").map(place)
    .sort((a, b) => ORDER.indexOf(a.kind) - ORDER.indexOf(b.kind));
  // The first library of each kind before a second of any, so many film
  // libraries never push music out.
  const firsts = ORDER.map((k) => places.find((p) => p.kind === k)).filter(Boolean);
  const kept = [...firsts, ...places.filter((p) => !firsts.includes(p))].slice(0, MAX_LIBRARIES);
  const more = places.filter((p) => !kept.includes(p));
  if (who.podcasts) more.push({ href: "#/podcasts", label: "Podcasts" });
  for (const lib of libraries) if (lib.kind === "audiobook") more.push({ href: libraryHref(lib), label: lib.name });
  if (who.live_music_archive) more.push({ href: "#/lma", label: "Live Music" });
  if (who.is_admin) more.push({ href: "#/activity", label: "Activity" });
  more.push({ href: "#/settings", label: "Settings" });
  const inBar = places.filter((p) => kept.includes(p));
  const bar = [{ href: "#/", label: "Home" }, ...inBar.filter((p) => p.kind !== "music")];
  if (who.live_tv) bar.push({ href: "#/live", label: "IPTV" });
  bar.push(...inBar.filter((p) => p.kind === "music"));
  return more.length > 1 ? { bar, more } : { bar: [...bar, ...more], more: [] };
}
