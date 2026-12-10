-- Add a successful connection time without inferring it from historical attempts.
ALTER TABLE pg_database_session ADD COLUMN connected_at TIMESTAMP(6) NULL;
CREATE INDEX ix_pg_database_session_recent ON pg_database_session (user_id,connected_at);
ALTER TABLE pg_desktop_session ADD COLUMN connected_at TIMESTAMP(6) NULL;
CREATE INDEX ix_pg_desktop_session_recent ON pg_desktop_session (user_id,connected_at);
