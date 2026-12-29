-- Where each person goes on in a friend's title (docs/FEATURES.md, Friends'
-- servers). On the friend's server this whole household is one user, so the
-- place kept there is nobody's in particular. Only what resuming needs: no
-- title, no time, and no row once it is watched to its end. item_id is the
-- friend's own id; title_hash is a hash of what the friend said the title was,
-- so a place is not used for another title that later has the same id.
CREATE TABLE peer_places (
    user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    peer_id     INTEGER NOT NULL REFERENCES peers(id) ON DELETE CASCADE,
    item_id     INTEGER NOT NULL,
    title_hash  TEXT NOT NULL,
    position_ms INTEGER NOT NULL CHECK (position_ms > 0),
    PRIMARY KEY (user_id, peer_id, item_id)
);
CREATE INDEX peer_places_peer ON peer_places (peer_id);
