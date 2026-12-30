// The rows a movie or TV library opens on, the same as the TV app's, in the
// same order (tv/.../ui/browse/LibraryRows.kt, MovieRows.kt and ShowRows.kt):
// Home's rows narrowed to this library, then its collections and genres. Keep
// the two in step.

const MIN_ITEMS = 3; // Fewer cards than this look broken more than sparse.
const GENRE_ROWS = 6;
const COLLECTION_ROWS = 4;
const ROW_ITEMS = 20;
const CONTINUE = "continue_watching";

// asShow is a show's card for an episode or season, keeping how far in it is.
function asShow(item) {
  if (item.kind === "show") return item;
  if (!item.show_id || !item.show_title) return null;
  return { id: item.show_id, kind: "show", library_id: item.library_id, title: item.show_title, has_poster: true, watch: item.watch, note: item.note };
}

// cards are a row's titles that belong to the library, each once: films for a
// movie library, shows for a TV one, so a binge is one poster.
export function cards(items, lib) {
  const seen = new Set();
  return items.filter((i) => i.library_id === lib.id)
    .map((i) => (lib.kind === "show" ? asShow(i) : i.kind === "movie" ? i : null))
    .filter((i) => i && !seen.has(i.id) && seen.add(i.id));
}

// buildRows puts the page together: Continue Watching (worth a row with one
// title), Recently Added, for films the seasonal rows, Recently Released and
// Unwatched Gems, then Home's other rows in Home's order, then collections and
// the genres no row covers yet. shelf holds the ids of the library's own
// collections: one that is on Home but hidden from the library stays out.
export function buildRows(lib, home, collections, shelf, genres) {
  const rows = [];
  const add = (row, { min = MIN_ITEMS, title = row.title } = {}) => {
    const items = cards(row.items || [], lib);
    if (items.length >= min && !rows.some((r) => r.id === row.id)) rows.push({ ...row, title, items });
  };
  const lead = (id, opts) => home.filter((r) => r.id === id).forEach((r) => add(r, opts));
  const films = lib.kind === "movie";
  lead(CONTINUE, { min: 1 });
  lead(`recently_added_${films ? "movies" : "tv"}:${lib.id}`, { title: "Recently Added" });
  if (films) {
    home.filter((r) => r.id.startsWith("seasonal:")).forEach((r) => add(r));
    lead("recently_released");
    lead("unwatched_gems");
  }
  for (const row of home) {
    if (row.id === CONTINUE || row.id.startsWith("recently_added")) continue;
    if (row.id.startsWith("collection:") && !shelf.has(Number(row.id.slice(11)))) continue;
    add(row);
  }
  collections.forEach((r) => add(r));
  const covered = new Set(rows.filter((r) => r.id.startsWith("genre:")).map((r) => r.id.slice(6).toLowerCase()));
  genres.filter((r) => !covered.has(r.title.toLowerCase())).forEach((r) => add(r));
  return rows;
}

// topGenres are the genres worth a row, the most common first.
export function topGenres(counts) {
  return counts.filter((g) => g.count >= MIN_ITEMS).sort((a, b) => b.count - a.count).slice(0, GENRE_ROWS).map((g) => g.value);
}

// topCollections are the collections worth a row: film series before the rest,
// which are often large smart lists, then the largest.
export function topCollections(all) {
  return all.filter((c) => c.item_count >= MIN_ITEMS)
    .sort((a, b) => Number(!!b.franchise) - Number(!!a.franchise) || b.item_count - a.item_count || a.name.localeCompare(b.name))
    .slice(0, COLLECTION_ROWS);
}

// loadRows asks the server for everything the page needs, all at once. Only
// Home has to answer; the rest are extras, left out when they fail.
export async function loadRows(api, lib) {
  const own = api(`/rows/${CONTINUE}:${lib.id}`).catch(() => null);
  const genres = api(`/libraries/${lib.id}/filters`).then((f) => Promise.all(topGenres(f.genres).map(async (name) => {
    const q = new URLSearchParams({ sort: "added", order: "desc", limit: String(ROW_ITEMS), genre: name });
    return { id: `genre:${name}`, kind: "genre", title: name, items: (await api(`/libraries/${lib.id}/items?${q}`)).items };
  }))).catch(() => []);
  // A TV library adds no collection rows of its own, but its list still says
  // which of Home's it may show.
  const shelf = api(`/libraries/${lib.id}/collections`).then(async ({ collections }) => ({
    ids: new Set(collections.map((c) => c.id)),
    rows: await Promise.all((lib.kind === "movie" ? topCollections(collections) : []).map(async (c) =>
      ({ id: `collection:${c.id}`, kind: "collection", title: c.name, items: (await api(`/collections/${c.id}?limit=${ROW_ITEMS}`)).items }))),
  })).catch(() => ({ ids: new Set(), rows: [] }));
  const [home, mine, g, c] = await Promise.all([api("/home"), own, genres, shelf]);
  // This library's own Continue Watching, so another library's titles do not
  // crowd it out; Home's when that did not load.
  const rows = (home.rows || []).map((r) => (r.id === CONTINUE && mine ? { ...mine, id: CONTINUE } : r));
  return buildRows(lib, rows, c.rows, c.ids, g);
}
