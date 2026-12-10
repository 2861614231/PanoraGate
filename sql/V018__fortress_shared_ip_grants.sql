-- Apply after V017. Existing grants retain their original IP scope.
ALTER TABLE bus_fortress_grant DROP FOREIGN KEY fk_fortress_grant_ip;
ALTER TABLE bus_fortress_grant MODIFY COLUMN asset_ip_id VARCHAR(36) NULL;
ALTER TABLE bus_fortress_grant ADD COLUMN shared_ips BOOLEAN NULL;
ALTER TABLE bus_fortress_grant ADD CONSTRAINT uq_fortress_shared_grant UNIQUE(role_id,endpoint_id,account_id,shared_ips);
ALTER TABLE bus_fortress_grant ADD CONSTRAINT fk_fortress_grant_ip
  FOREIGN KEY(asset_ip_id,fortress_asset_id) REFERENCES bus_fortress_asset_ip(id,fortress_asset_id) ON DELETE CASCADE;
