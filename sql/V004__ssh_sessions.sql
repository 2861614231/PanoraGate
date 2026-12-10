-- Apply once after V003. Historical session records intentionally survive resource deletion.
CREATE TABLE pg_ssh_host_key (
 endpoint_id VARCHAR(36) NOT NULL,
 asset_ip_id VARCHAR(36) NOT NULL,
 host_address VARCHAR(64) NOT NULL,
 port INT NOT NULL,
 fingerprint VARCHAR(64) NOT NULL,
 updated_by VARCHAR(64) NOT NULL,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 PRIMARY KEY(endpoint_id,asset_ip_id),
 FOREIGN KEY(endpoint_id) REFERENCES bus_fortress_endpoint(id) ON DELETE CASCADE,
 FOREIGN KEY(asset_ip_id) REFERENCES bus_fortress_asset_ip(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE pg_ssh_policy (
 endpoint_id VARCHAR(36) NOT NULL PRIMARY KEY,
 revision BIGINT NOT NULL,
 mode VARCHAR(16) NOT NULL,
 commands_json TEXT NOT NULL,
 zone_id VARCHAR(64) NOT NULL,
 weekdays VARCHAR(16) NOT NULL,
 time_start VARCHAR(5) NOT NULL,
 time_end VARCHAR(5) NOT NULL,
 date_from VARCHAR(10), date_to VARCHAR(10),
 approval_required BOOLEAN NOT NULL DEFAULT FALSE,
 updated_by VARCHAR(64) NOT NULL,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(endpoint_id) REFERENCES bus_fortress_endpoint(id) ON DELETE CASCADE,
 CHECK(mode IN ('DENYLIST','ALLOWLIST'))
) ENGINE=InnoDB;

CREATE TABLE pg_ssh_approval (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 endpoint_id VARCHAR(36) NOT NULL,
 asset_ip_id VARCHAR(36) NOT NULL,
 account_id VARCHAR(36) NOT NULL,
 asset_name VARCHAR(128) NOT NULL,
 host_address VARCHAR(64) NOT NULL,
 account_name VARCHAR(128) NOT NULL,
 policy_revision BIGINT NOT NULL,
 reason VARCHAR(500) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 requested_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 expires_at TIMESTAMP NOT NULL,
 reviewer_id BIGINT, decided_at TIMESTAMP NULL,
 CHECK(status IN ('PENDING','APPROVED','REJECTED','USED')),
 INDEX ix_pg_ssh_approval_user(user_id,requested_at)
) ENGINE=InnoDB;

CREATE TABLE pg_ssh_session (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 endpoint_id VARCHAR(36) NOT NULL,
 asset_ip_id VARCHAR(36) NOT NULL,
 account_id VARCHAR(36) NOT NULL,
 asset_name VARCHAR(128) NOT NULL,
 host_address VARCHAR(64) NOT NULL,
 port INT NOT NULL,
 account_name VARCHAR(128) NOT NULL,
 fingerprint VARCHAR(64) NOT NULL,
 client_ip VARCHAR(64) NOT NULL,
 state VARCHAR(16) NOT NULL,
 close_reason VARCHAR(64),
 recording_state VARCHAR(16) NOT NULL,
 started_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 ended_at TIMESTAMP NULL,
 INDEX ix_pg_ssh_session_user(user_id,started_at)
) ENGINE=InnoDB;

CREATE TABLE pg_ssh_event (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 session_id VARCHAR(36) NOT NULL,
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
 FOREIGN KEY(session_id) REFERENCES pg_ssh_session(id),
 INDEX ix_pg_ssh_event_session(session_id,id)
) ENGINE=InnoDB;
