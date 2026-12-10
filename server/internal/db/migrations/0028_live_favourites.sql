-- The IPTV screen on the TV (docs/BACKLOG.md item 6): each person's favourite
-- channels and the channels they watched last, and the guide's programme
-- artwork. Each account, household profile and invited device is a users row
-- with its own lists, as with watch state. A channel keeps its id across a
-- playlist's refresh (matched by its tvg-id or stream URL in Sync), so both
-- lists key on it; a channel turned off or gone from its playlist drops out of
-- them when listed, and a removed provider's channels take their rows along.
CREATE TABLE live_favourites (
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    channel_id INTEGER NOT NULL REFERENCES channels(id) ON DELETE CASCADE,
    added_at   INTEGER NOT NULL,
    PRIMARY KEY (user_id, channel_id)
);

-- Written by the server when a person starts watching a channel, never by a
-- client; only the newest few per person are kept.
CREATE TABLE live_recent (
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    channel_id INTEGER NOT NULL REFERENCES channels(id) ON DELETE CASCADE,
    watched_at INTEGER NOT NULL,
    PRIMARY KEY (user_id, channel_id)
);
CREATE INDEX live_recent_by_user ON live_recent (user_id, watched_at);

-- The XMLTV programme's <icon src>. It stays on the server: clients ask for
-- the picture through VCRX, which fetches it from public addresses only.
ALTER TABLE programs ADD COLUMN icon_url TEXT;
