-- Login-approval windows. Existing work orders retain their original deadline and single use.
ALTER TABLE pg_ssh_approval ADD COLUMN usage_mode VARCHAR(16) NOT NULL DEFAULT 'once';
ALTER TABLE pg_ssh_approval ADD COLUMN window_start TIMESTAMP(3) NULL;
ALTER TABLE pg_ssh_approval ADD COLUMN window_end TIMESTAMP(3) NULL;
ALTER TABLE pg_ssh_approval ADD COLUMN used_count INT NOT NULL DEFAULT 0;
ALTER TABLE pg_ssh_approval ADD COLUMN cancelled_at TIMESTAMP NULL;
ALTER TABLE pg_ssh_approval ADD COLUMN decision_reason VARCHAR(500) NULL;
ALTER TABLE pg_database_approval ADD COLUMN usage_mode VARCHAR(16) NOT NULL DEFAULT 'once';
ALTER TABLE pg_database_approval ADD COLUMN window_start TIMESTAMP(3) NULL;
ALTER TABLE pg_database_approval ADD COLUMN window_end TIMESTAMP(3) NULL;
ALTER TABLE pg_database_approval ADD COLUMN used_count INT NOT NULL DEFAULT 0;
ALTER TABLE pg_database_approval ADD COLUMN cancelled_at TIMESTAMP NULL;
ALTER TABLE pg_database_approval ADD COLUMN decision_reason VARCHAR(500) NULL;
ALTER TABLE pg_desktop_approval ADD COLUMN usage_mode VARCHAR(16) NOT NULL DEFAULT 'once';
ALTER TABLE pg_desktop_approval ADD COLUMN window_start TIMESTAMP(3) NULL;
ALTER TABLE pg_desktop_approval ADD COLUMN window_end TIMESTAMP(3) NULL;
ALTER TABLE pg_desktop_approval ADD COLUMN used_count INT NOT NULL DEFAULT 0;
ALTER TABLE pg_desktop_approval ADD COLUMN cancelled_at TIMESTAMP NULL;
ALTER TABLE pg_desktop_approval ADD COLUMN decision_reason VARCHAR(500) NULL;

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT rm.role_id,3050 FROM sys_role_menu rm WHERE rm.menu_id=3001
AND NOT EXISTS (SELECT 1 FROM sys_role_menu existing WHERE existing.role_id=rm.role_id AND existing.menu_id=3050);

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT rm.role_id,3043 FROM sys_role_menu rm WHERE rm.menu_id=3050
AND NOT EXISTS (SELECT 1 FROM sys_role_menu existing WHERE existing.role_id=rm.role_id AND existing.menu_id=3043);
