-- Apply once after V001 in a new PanoraGate database. Not an old-system data converter.
CREATE TABLE bus_fortress_asset (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 asset_name VARCHAR(128) NOT NULL,
 system_type VARCHAR(64),
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 source_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
 create_by VARCHAR(64), create_time TIMESTAMP NULL,
 update_by VARCHAR(64), update_time TIMESTAMP NULL,
 remark VARCHAR(500)
) ENGINE=InnoDB;

CREATE TABLE bus_fortress_asset_ip (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 fortress_asset_id VARCHAR(36) NOT NULL,
 ip_address VARCHAR(64) NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 source_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
 priority INT NOT NULL DEFAULT 0,
 CONSTRAINT uq_fortress_ip_address UNIQUE(fortress_asset_id,ip_address),
 CONSTRAINT uq_fortress_ip_asset UNIQUE(id,fortress_asset_id),
 CONSTRAINT fk_fortress_ip_asset FOREIGN KEY(fortress_asset_id) REFERENCES bus_fortress_asset(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE bus_fortress_endpoint (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 fortress_asset_id VARCHAR(36) NOT NULL,
 component_name VARCHAR(128) NOT NULL,
 protocol VARCHAR(32) NOT NULL,
 component_version VARCHAR(64),
 source_port INT NOT NULL,
 override_port INT NULL,
 default_ip_id VARCHAR(36) NOT NULL,
 enabled BOOLEAN NOT NULL DEFAULT TRUE,
 source_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
 CONSTRAINT ck_fortress_port CHECK(source_port BETWEEN 1 AND 65535 AND (override_port IS NULL OR override_port BETWEEN 1 AND 65535)),
 CONSTRAINT ck_fortress_protocol CHECK(protocol IN ('ssh','mysql','postgresql','redis')),
 CONSTRAINT uq_fortress_endpoint_asset UNIQUE(id,fortress_asset_id),
 CONSTRAINT fk_fortress_endpoint_asset FOREIGN KEY(fortress_asset_id) REFERENCES bus_fortress_asset(id) ON DELETE CASCADE,
 CONSTRAINT fk_fortress_endpoint_ip FOREIGN KEY(default_ip_id,fortress_asset_id) REFERENCES bus_fortress_asset_ip(id,fortress_asset_id)
) ENGINE=InnoDB;

CREATE TABLE bus_fortress_account (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 fortress_endpoint_id VARCHAR(36) NOT NULL,
 fortress_asset_id VARCHAR(36) NOT NULL,
 account VARCHAR(128) NOT NULL,
 password TEXT,
 secret_key VARCHAR(512) NOT NULL,
 param_json MEDIUMTEXT,
 param_schema_version VARCHAR(16),
 create_time TIMESTAMP NULL, update_time TIMESTAMP NULL,
 CONSTRAINT uq_fortress_account_name UNIQUE(fortress_endpoint_id,account),
 CONSTRAINT uq_fortress_account_endpoint UNIQUE(id,fortress_endpoint_id,fortress_asset_id),
 CONSTRAINT fk_fortress_account_endpoint FOREIGN KEY(fortress_endpoint_id,fortress_asset_id) REFERENCES bus_fortress_endpoint(id,fortress_asset_id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE bus_fortress_role (
 role_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 role_name VARCHAR(128) NOT NULL,
 status CHAR(1) NOT NULL DEFAULT '0',
 role_sort BIGINT NOT NULL DEFAULT 0,
 remark VARCHAR(500), create_time TIMESTAMP NULL, update_time TIMESTAMP NULL,
 CONSTRAINT uq_fortress_role_name UNIQUE(role_name)
) ENGINE=InnoDB;

CREATE TABLE bus_fortress_role_user (
 fortress_role_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 PRIMARY KEY(fortress_role_id,user_id),
 CONSTRAINT fk_fortress_member_role FOREIGN KEY(fortress_role_id) REFERENCES bus_fortress_role(role_id) ON DELETE CASCADE,
 CONSTRAINT fk_fortress_member_user FOREIGN KEY(user_id) REFERENCES sys_user(user_id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE bus_fortress_grant (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 role_id BIGINT NOT NULL,
 endpoint_id VARCHAR(36) NOT NULL,
 asset_ip_id VARCHAR(36) NOT NULL,
 account_id VARCHAR(36) NOT NULL,
 fortress_asset_id VARCHAR(36) NOT NULL,
 CONSTRAINT uq_fortress_grant UNIQUE(role_id,endpoint_id,asset_ip_id,account_id),
 CONSTRAINT fk_fortress_grant_role FOREIGN KEY(role_id) REFERENCES bus_fortress_role(role_id) ON DELETE CASCADE,
 CONSTRAINT fk_fortress_grant_account FOREIGN KEY(account_id,endpoint_id,fortress_asset_id) REFERENCES bus_fortress_account(id,fortress_endpoint_id,fortress_asset_id) ON DELETE CASCADE,
 CONSTRAINT fk_fortress_grant_ip FOREIGN KEY(asset_ip_id,fortress_asset_id) REFERENCES bus_fortress_asset_ip(id,fortress_asset_id) ON DELETE CASCADE
) ENGINE=InnoDB;
