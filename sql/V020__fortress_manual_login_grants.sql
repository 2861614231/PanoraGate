ALTER TABLE bus_fortress_grant DROP FOREIGN KEY fk_fortress_grant_account;
ALTER TABLE bus_fortress_grant MODIFY COLUMN account_id VARCHAR(36) NULL;
ALTER TABLE bus_fortress_grant ADD CONSTRAINT fk_fortress_grant_account
  FOREIGN KEY(account_id,endpoint_id,fortress_asset_id) REFERENCES bus_fortress_account(id,fortress_endpoint_id,fortress_asset_id) ON DELETE CASCADE;
ALTER TABLE bus_fortress_grant ADD CONSTRAINT fk_fortress_grant_endpoint
  FOREIGN KEY(endpoint_id,fortress_asset_id) REFERENCES bus_fortress_endpoint(id,fortress_asset_id) ON DELETE CASCADE;
