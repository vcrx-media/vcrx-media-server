-- What a person keeps about titles: a watchlist, their own ratings and lists
-- they name. Each belongs to one user; nobody else sees it. Always movies and
-- shows, never a season or an episode.
CREATE TABLE watchlist (
    user_id  INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    item_id  INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    added_at INTEGER NOT NULL,
    PRIMARY KEY (user_id, item_id)
);
CREATE INDEX watchlist_item ON watchlist (item_id);

-- Out of ten, so half stars fit. Apart from item_ratings, which holds what
-- IMDb and TMDb say.
CREATE TABLE user_ratings (
    user_id  INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    item_id  INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    rating   INTEGER NOT NULL CHECK (rating BETWEEN 1 AND 10),
    rated_at INTEGER NOT NULL,
    PRIMARY KEY (user_id, item_id)
);
CREATE INDEX user_ratings_item ON user_ratings (item_id);

-- AUTOINCREMENT: a deleted list's id is never given to another, which an app
-- still showing the old one would then change.
CREATE TABLE user_lists (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name       TEXT NOT NULL COLLATE NOCASE,
    created_at INTEGER NOT NULL,
    UNIQUE (user_id, name)
);

CREATE TABLE user_list_items (
    list_id  INTEGER NOT NULL REFERENCES user_lists(id) ON DELETE CASCADE,
    item_id  INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
    added_at INTEGER NOT NULL,
    PRIMARY KEY (list_id, item_id)
);
CREATE INDEX user_list_items_item ON user_list_items (item_id);
