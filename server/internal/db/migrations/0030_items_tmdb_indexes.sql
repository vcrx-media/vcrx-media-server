-- Up Next for films (#198): find a series' films by collection, and a film's
-- other copies by TMDb id, without reading every item. Up Next took about
-- 27 ms with 9,000 watch rows; these keep it in step with the number of
-- series rather than the size of the library.
CREATE INDEX IF NOT EXISTS items_tmdb_collection ON items (tmdb_collection_id) WHERE tmdb_collection_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS items_tmdb_id ON items (tmdb_id) WHERE tmdb_id IS NOT NULL;
