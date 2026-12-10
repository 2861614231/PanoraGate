-- Apply once after V005. Existing sessions were created through the web entry.
ALTER TABLE pg_ssh_session ADD COLUMN entry_type VARCHAR(16) NOT NULL DEFAULT 'WEB';
ALTER TABLE pg_ssh_session ADD CONSTRAINT chk_pg_ssh_entry_type CHECK (entry_type IN ('WEB','NATIVE'));
