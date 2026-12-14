ALTER TABLE urls ADD COLUMN owner_id BIGINT REFERENCES users(id);
CREATE INDEX idx_urls_owner ON urls (owner_id, created_at DESC);
