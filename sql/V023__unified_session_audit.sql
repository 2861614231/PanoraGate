CREATE TABLE pg_fortress_audit_event (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source VARCHAR(16) NOT NULL CHECK (source IN ('SSH','DATABASE','DESKTOP')),
 session_id VARCHAR(36) NOT NULL,
 user_id BIGINT NOT NULL,
 attempt_id BIGINT NULL,
 phase VARCHAR(16) NOT NULL,
 protocol VARCHAR(32) NOT NULL,
 command_text TEXT NOT NULL,
 reply_text MEDIUMTEXT NOT NULL,
 outcome VARCHAR(16),
 command_source VARCHAR(32),
 content_type VARCHAR(32),
 content_truncated BOOLEAN NOT NULL DEFAULT FALSE,
 time_offset BIGINT NOT NULL,
 created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 INDEX ix_pg_fortress_audit_session(source,session_id,id)
) ENGINE=InnoDB;

DROP TABLE IF EXISTS pg_ssh_event;
DROP TABLE IF EXISTS pg_database_event;
DROP TABLE IF EXISTS pg_desktop_event;
