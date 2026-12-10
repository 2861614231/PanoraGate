CREATE TABLE pg_user_preference (
 user_id BIGINT NOT NULL,
 preference_type VARCHAR(16) NOT NULL,
 preference_item VARCHAR(32) NOT NULL,
 preference_value TEXT NOT NULL,
 PRIMARY KEY (user_id,preference_type,preference_item)
) ENGINE=InnoDB;

CREATE TABLE pg_terminal_command_snippet (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 name VARCHAR(80) NOT NULL,
 group_name VARCHAR(80) NOT NULL DEFAULT '',
 command_text TEXT NOT NULL,
 updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
 INDEX ix_pg_terminal_snippet_user (user_id,updated_at)
) ENGINE=InnoDB;

CREATE TABLE pg_terminal_favorite (
 user_id BIGINT NOT NULL,
 endpoint_id VARCHAR(36) NOT NULL,
 asset_ip_id VARCHAR(36) NOT NULL,
 PRIMARY KEY (user_id,endpoint_id,asset_ip_id)
) ENGINE=InnoDB;

ALTER TABLE pg_ssh_session ADD COLUMN connected_at TIMESTAMP(6) NULL;
CREATE INDEX ix_pg_ssh_session_recent ON pg_ssh_session (user_id,connected_at);
