-- "My links" is paged by keyset:  WHERE owner_id = ? AND id < ? ORDER BY id DESC LIMIT n
-- An index only avoids a sort when its column order matches the query. The V3 index is
-- (owner_id, created_at DESC), but we page by id (unique, so no ties between pages), so we
-- replace it with (owner_id, id DESC). Postgres can then walk the index from the cursor
-- and stop after n rows, however deep the page is.
DROP INDEX IF EXISTS idx_urls_owner;
CREATE INDEX idx_urls_owner_id ON urls (owner_id, id DESC);
