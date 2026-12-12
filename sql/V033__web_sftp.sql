-- One complete SSH grant owns each root and operation set. NULL = disabled.
ALTER TABLE bus_fortress_grant ADD COLUMN sftp_root VARCHAR(1024) NULL;
ALTER TABLE bus_fortress_grant ADD COLUMN sftp_actions VARCHAR(128) NULL;
ALTER TABLE bus_fortress_grant ADD COLUMN sftp_exclusions TEXT NULL;
ALTER TABLE pg_ssh_session DROP CONSTRAINT chk_pg_ssh_entry_type;
ALTER TABLE pg_ssh_session ADD CONSTRAINT chk_pg_ssh_entry_type CHECK (entry_type IN ('WEB','NATIVE','WEB_SFTP'));

CREATE TABLE pg_sftp_event (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 session_id VARCHAR(36) NOT NULL,
 grant_id BIGINT NOT NULL,
 operation VARCHAR(16) NOT NULL,
 source_path TEXT NOT NULL,
 target_path TEXT,
 status VARCHAR(16) NOT NULL,
 transferred_bytes BIGINT NOT NULL DEFAULT 0,
 sha256 VARCHAR(64),
 started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 ended_at TIMESTAMP(6) NULL,
 FOREIGN KEY(session_id) REFERENCES pg_ssh_session(id),
 INDEX ix_sftp_session (session_id,id)
) ENGINE=InnoDB;
