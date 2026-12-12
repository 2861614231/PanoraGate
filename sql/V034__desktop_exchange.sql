-- Desktop access alone must not grant either direction of clipboard access or a mapped drive.
ALTER TABLE bus_fortress_grant ADD COLUMN clipboard_upload BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE bus_fortress_grant ADD COLUMN clipboard_download BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE bus_fortress_grant ADD COLUMN rdp_drive BOOLEAN NOT NULL DEFAULT FALSE;
