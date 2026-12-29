-- "What should we watch?" (docs/RECOMMENDATIONS.md).
--
-- A title a person said "not this" to. It stays out of their own picks until
-- they take it back; nobody else's picks change. Always a movie or a show.
CREATE TABLE picks_dismissed (
    user_id      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    item_id      INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    dismissed_at INTEGER NOT NULL,
    PRIMARY KEY (user_id, item_id)
);
CREATE INDEX picks_dismissed_item ON picks_dismissed (item_id);

-- Whether other household members may include this profile when they ask for
-- something to watch together. Off until the person turns it on themselves;
-- for a kid's profile, until an admin does.
ALTER TABLE users ADD COLUMN shared_picks INTEGER NOT NULL DEFAULT 0 CHECK (shared_picks IN (0, 1));
