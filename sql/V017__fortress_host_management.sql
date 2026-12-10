-- Apply once after V016. Existing hosts start ungrouped with no specifications.
CREATE TABLE pg_fortress_host_group (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 parent_id VARCHAR(36),
 parent_scope VARCHAR(36) NOT NULL,
 group_name VARCHAR(128) NOT NULL,
 CONSTRAINT uq_pg_host_group_scope_name UNIQUE(parent_scope,group_name),
 CONSTRAINT fk_pg_host_group_parent FOREIGN KEY(parent_id) REFERENCES pg_fortress_host_group(id)
) ENGINE=InnoDB;

ALTER TABLE bus_fortress_asset ADD COLUMN asset_group_id VARCHAR(36) NULL;
ALTER TABLE bus_fortress_asset ADD CONSTRAINT fk_pg_asset_host_group
 FOREIGN KEY(asset_group_id) REFERENCES pg_fortress_host_group(id);

CREATE TABLE pg_fortress_host_spec (
 asset_id VARCHAR(36) NOT NULL PRIMARY KEY,
 serial_number VARCHAR(128), manufacturer VARCHAR(128), device_model VARCHAR(128), system_name VARCHAR(128),
 cpu_model VARCHAR(128), cpu_cores INT, cpu_threads INT, cpu_speed VARCHAR(64),
 memory_size VARCHAR(64), disk_size VARCHAR(64), upload_bandwidth VARCHAR(64), download_bandwidth VARCHAR(64),
 public_address VARCHAR(128), private_address VARCHAR(128), owner_name VARCHAR(128),
 provisioned_on DATE, expires_on DATE,
 CONSTRAINT fk_pg_host_spec_asset FOREIGN KEY(asset_id) REFERENCES bus_fortress_asset(id) ON DELETE CASCADE
) ENGINE=InnoDB;

