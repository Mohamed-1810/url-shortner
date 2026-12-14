CREATE SEQUENCE IF NOT EXISTS urls_id_seq START WITH 1 INCREMENT BY 1;

CREATE TABLE urls (
    id          BIGINT PRIMARY KEY DEFAULT nextval('urls_id_seq'),
    short_code  VARCHAR(16) NOT NULL UNIQUE,
    long_url    TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at  TIMESTAMPTZ,
    click_count BIGINT      NOT NULL DEFAULT 0
);
