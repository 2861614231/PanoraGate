-- Apply once after V007. Database audit is persisted in the platform MySQL database.
CREATE TABLE pg_database_policy (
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

CREATE TABLE pg_database_approval (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 endpoint_id VARCHAR(36) NOT NULL,
 asset_ip_id VARCHAR(36) NOT NULL,
 account_id VARCHAR(36) NOT NULL,
 asset_name VARCHAR(128) NOT NULL,
 host_address VARCHAR(64) NOT NULL,
 account_name VARCHAR(128) NOT NULL,
 policy_revision BIGINT NOT NULL,
 target_version VARCHAR(64) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 requested_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 expires_at TIMESTAMP NOT NULL,
 reviewer_id BIGINT, decided_at TIMESTAMP NULL,
 CHECK(status IN ('PENDING','APPROVED','REJECTED','USED')),
 INDEX ix_pg_database_approval_user(user_id,requested_at)
) ENGINE=InnoDB;

CREATE TABLE pg_database_session (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 user_id BIGINT NOT NULL,
 endpoint_id VARCHAR(36) NOT NULL,
 asset_ip_id VARCHAR(36) NOT NULL,
 account_id VARCHAR(36) NOT NULL,
 asset_name VARCHAR(128) NOT NULL,
 host_address VARCHAR(64) NOT NULL,
 port INT NOT NULL,
 account_name VARCHAR(128) NOT NULL,
 protocol VARCHAR(32) NOT NULL,
 client_ip VARCHAR(64) NOT NULL,
 state VARCHAR(16) NOT NULL,
 close_reason VARCHAR(64),
 started_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 ended_at TIMESTAMP NULL,
 INDEX ix_pg_database_session_user(user_id,started_at)
) ENGINE=InnoDB;

CREATE TABLE pg_database_event (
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
 FOREIGN KEY(session_id) REFERENCES pg_database_session(id),
 INDEX ix_pg_database_event_session(session_id,id)
) ENGINE=InnoDB;

INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES
(3007,'数据库会话',3000,7,'database-sessions','fortress/database-sessions/index','DatabaseSessions',1,1,'C','0','0','fortress:target:list','list','admin',CURRENT_TIMESTAMP),
(3008,'数据库登录审批',3000,8,'database-approvals','fortress/database-approvals/index','DatabaseApprovals',1,1,'C','0','0','fortress:database:approve','validCode','admin',CURRENT_TIMESTAMP),
(3016,'查看全部数据库审计',3007,1,'','','',1,1,'F','0','0','fortress:database:audit','#','admin',CURRENT_TIMESTAMP),
(3017,'关闭全部数据库会话',3007,2,'','','',1,1,'F','0','0','fortress:database:close','#','admin',CURRENT_TIMESTAMP);
INSERT INTO sys_role_menu(role_id,menu_id) SELECT 1,menu_id FROM sys_menu WHERE menu_id IN (3007,3008,3016,3017);
