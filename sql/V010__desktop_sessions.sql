-- Apply once after V009. Community RDP/VNC access and audit.
ALTER TABLE bus_fortress_endpoint DROP CHECK ck_fortress_protocol;
ALTER TABLE bus_fortress_endpoint ADD CONSTRAINT ck_fortress_protocol CHECK(protocol IN ('ssh','mysql','postgresql','redis','rdp','vnc'));
CREATE TABLE pg_desktop_policy (
 endpoint_id VARCHAR(36) NOT NULL PRIMARY KEY,
 revision BIGINT NOT NULL,
 zone_id VARCHAR(64) NOT NULL,
 weekdays VARCHAR(16) NOT NULL,
 time_start VARCHAR(5) NOT NULL,
 time_end VARCHAR(5) NOT NULL,
 date_from VARCHAR(10), date_to VARCHAR(10),
 approval_required BOOLEAN NOT NULL DEFAULT FALSE,
 updated_by VARCHAR(64) NOT NULL,
 updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 FOREIGN KEY(endpoint_id) REFERENCES bus_fortress_endpoint(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE pg_desktop_approval (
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
 INDEX ix_pg_desktop_approval_user(user_id,requested_at)
) ENGINE=InnoDB;

CREATE TABLE pg_desktop_session (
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
 recording_state VARCHAR(16) NOT NULL DEFAULT 'NONE',
 recording_bytes BIGINT NOT NULL DEFAULT 0,
 close_reason VARCHAR(64),
 started_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
 ended_at TIMESTAMP NULL,
 INDEX ix_pg_desktop_session_user(user_id,started_at)
) ENGINE=InnoDB;

CREATE TABLE pg_desktop_event (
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
 FOREIGN KEY(session_id) REFERENCES pg_desktop_session(id),
 INDEX ix_pg_desktop_event_session(session_id,id)
) ENGINE=InnoDB;

INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES
(3030,'桌面会话',3000,10,'desktop-sessions','fortress/desktop-sessions/index','DesktopSessions',1,1,'C','0','0','fortress:target:list','monitor','admin',CURRENT_TIMESTAMP),
(3031,'桌面登录审批',3000,11,'desktop-approvals','fortress/desktop-approvals/index','DesktopApprovals',1,1,'C','0','0','fortress:desktop:approve','validCode','admin',CURRENT_TIMESTAMP),
(3032,'查看全部桌面审计',3030,1,'','','',1,1,'F','0','0','fortress:desktop:audit','#','admin',CURRENT_TIMESTAMP),
(3033,'关闭全部桌面会话',3030,2,'','','',1,1,'F','0','0','fortress:desktop:close','#','admin',CURRENT_TIMESTAMP);
INSERT INTO sys_role_menu(role_id,menu_id) SELECT 1,menu_id FROM sys_menu WHERE menu_id IN (3030,3031,3032,3033);
