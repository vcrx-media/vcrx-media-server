-- Make every show due for TMDb once. A show split by its release names ("Show
-- 2007" beside "Show") can now be matched by the year a season aired, and shows
-- sharing a TMDb id are merged, but only when it is recorded how they matched.
UPDATE tmdb_state SET checked_at = 0 WHERE item_id IN (SELECT id FROM items WHERE kind = 'show');
