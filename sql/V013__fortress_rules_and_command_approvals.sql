-- Fortress rule groups, global defaults, role bindings, and command approvals.
CREATE TABLE IF NOT EXISTS pg_fortress_rule_group (
  id VARCHAR(36) NOT NULL PRIMARY KEY,
  group_name VARCHAR(128) NOT NULL,
  rule_type VARCHAR(32) NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  priority INT NOT NULL DEFAULT 0,
  remark VARCHAR(500),
  revision BIGINT NOT NULL DEFAULT 1,
  created_by VARCHAR(64),
  updated_by VARCHAR(64),
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uq_pg_rule_group_name_type (group_name, rule_type),
  KEY ix_pg_rule_group_type (rule_type, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS pg_fortress_rule (
  id VARCHAR(36) NOT NULL PRIMARY KEY,
  group_id VARCHAR(36) NOT NULL,
  rule_name VARCHAR(128) NOT NULL,
  rule_type VARCHAR(32) NOT NULL,
  rule_content LONGTEXT NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  priority INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uq_pg_rule_name_group (group_id, rule_name),
  KEY ix_pg_rule_group_enabled (group_id, enabled, priority),
  CONSTRAINT fk_pg_rule_group FOREIGN KEY (group_id) REFERENCES pg_fortress_rule_group(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS pg_fortress_role_rule_group (
  role_id BIGINT NOT NULL,
  group_id VARCHAR(36) NOT NULL,
  priority INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (role_id, group_id),
  KEY ix_pg_role_rule_group (group_id, role_id),
  CONSTRAINT fk_pg_role_rule_role FOREIGN KEY (role_id) REFERENCES bus_fortress_role(role_id) ON DELETE CASCADE,
  CONSTRAINT fk_pg_role_rule_group FOREIGN KEY (group_id) REFERENCES pg_fortress_rule_group(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS pg_fortress_global_rule (
  id VARCHAR(36) NOT NULL PRIMARY KEY,
  rule_name VARCHAR(128) NOT NULL,
  rule_type VARCHAR(32) NOT NULL,
  rule_content LONGTEXT NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  priority INT NOT NULL DEFAULT 0,
  updated_by VARCHAR(64),
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY ix_pg_global_rule_type (rule_type, enabled, priority)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS pg_command_approval (
  id VARCHAR(36) NOT NULL PRIMARY KEY,
  request_key CHAR(64) NOT NULL,
  applicant_id BIGINT NOT NULL,
  applicant_name VARCHAR(64),
  reviewer_ids VARCHAR(512) NOT NULL,
  session_id VARCHAR(36),
  endpoint_id VARCHAR(36) NOT NULL,
  asset_ip_id VARCHAR(36) NOT NULL,
  account_id VARCHAR(36) NOT NULL,
  asset_name VARCHAR(128) NOT NULL,
  host_address VARCHAR(64) NOT NULL,
  account_name VARCHAR(128) NOT NULL,
  protocol VARCHAR(24) NOT NULL,
  command_text TEXT NOT NULL,
  rule_name VARCHAR(128) NOT NULL,
  rule_revision CHAR(64) NOT NULL,
  reason VARCHAR(256) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  expires_at TIMESTAMP NOT NULL,
  reviewer_id BIGINT,
  decided_at TIMESTAMP NULL,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  KEY ix_pg_command_approval_key (request_key, status, expires_at),
  KEY ix_pg_command_approval_applicant (applicant_id, created_at),
  KEY ix_pg_command_approval_expiry (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE pg_ssh_approval ADD COLUMN reviewer_ids VARCHAR(512) NULL;
ALTER TABLE pg_database_approval ADD COLUMN reviewer_ids VARCHAR(512) NULL;
ALTER TABLE pg_desktop_approval ADD COLUMN reviewer_ids VARCHAR(512) NULL;

INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES
(3045,'规则管理',3041,3,'rules','fortress/rules/index','FortressRules',1,1,'C','0','0','fortress:rule:list','edit','admin',CURRENT_TIMESTAMP),
(3046,'命令审批',3043,4,'commands','fortress/command-approvals/index','FortressCommandApprovals',1,1,'C','0','0','fortress:command:approve','validCode','admin',CURRENT_TIMESTAMP),
(3047,'编辑规则',3045,1,'','','',1,1,'F','0','0','fortress:rule:edit','#','admin',CURRENT_TIMESTAMP),
(3048,'审批敏感命令',3046,1,'','','',1,1,'F','0','0','fortress:command:approve','#','admin',CURRENT_TIMESTAMP);
INSERT INTO sys_role_menu(role_id,menu_id) VALUES (1,3045),(1,3046),(1,3047),(1,3048);
