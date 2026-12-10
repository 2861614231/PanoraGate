-- One active KEK for this database. Both fields are set together only after verification.
-- Existing installations must retain the ORIGINAL credential master key when first applying this migration.
CREATE TABLE pg_credential_key_state (
  singleton_id SMALLINT NOT NULL PRIMARY KEY,
  kek_id VARCHAR(36),
  key_check VARCHAR(512),
  CONSTRAINT ck_pg_credential_key_singleton CHECK (singleton_id = 1),
  CONSTRAINT ck_pg_credential_key_pair CHECK ((kek_id IS NULL AND key_check IS NULL) OR (kek_id IS NOT NULL AND key_check IS NOT NULL))
) ENGINE=InnoDB;
INSERT INTO pg_credential_key_state(singleton_id) VALUES (1);
