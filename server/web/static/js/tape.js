// What Home says about time and place on the tape: a VCR's counter, when a film
// would end, how much is left. The TV app has the same rules in TapeTime.kt;
// keep the two in step. No DOM here.

const playable = (item) => item.kind === "movie" || item.kind === "episode";

// Where a half-watched film or episode stopped; 0 when it is not half-watched.
export function stoppedAt(item) {
  const w = item.watch || {};
  return playable(item) && !w.played && w.position_ms > 0 ? w.position_ms : 0;
}

// "0:42:10"
export function counter(ms) {
  const s = Math.floor(Math.max(0, ms) / 1000);
  const two = (n) => String(n).padStart(2, "0");
  return `${Math.floor(s / 3600)}:${two(Math.floor(s / 60) % 60)}:${two(s % 60)}`;
}

// What is left to play, from where it stopped; null for a show, or with no length known.
export function leftMs(item) {
  const length = (item.watch && item.watch.duration_ms) || item.runtime_ms;
  return playable(item) && length > 0 ? Math.max(0, length - stoppedAt(item)) : null;
}

// "42 min left" on a half-watched title, else "".
export function left(item) {
  const ms = leftMs(item);
  if (!stoppedAt(item) || ms === null) return "";
  const minutes = Math.floor(ms / 60000), h = Math.floor(minutes / 60), m = minutes % 60;
  if (!minutes) return "Ending";
  return `${[h ? `${h} h` : "", m ? `${m} min` : ""].filter(Boolean).join(" ")} left`;
}

// "Ends 9:42 PM", in the browser's own 12 or 24 hour style, if play were pressed now.
export function ends(item, now, locale = []) {
  const ms = leftMs(item);
  return ms === null ? "" : `Ends ${new Date(now + ms).toLocaleTimeString(locale, { hour: "numeric", minute: "2-digit" })}`;
}

// "03 / 20": a card's place in its row. "" for a row of one.
export function place(index, count) {
  const two = (n) => String(n).padStart(2, "0");
  return count < 2 || index < 0 || index >= count ? "" : `${two(index + 1)} / ${two(count)}`;
}
