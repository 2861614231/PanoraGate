START TRANSACTION;

DELETE FROM sys_role_menu
WHERE menu_id IN (
    SELECT menu_id FROM sys_menu
    WHERE component = 'fortress/password-changes/index'
       OR perms LIKE 'fortress:password:%'
       OR perms = 'system:user:resetPwd'
);

DELETE FROM sys_menu
WHERE component = 'fortress/password-changes/index'
   OR perms LIKE 'fortress:password:%'
   OR perms = 'system:user:resetPwd';

DELETE FROM sys_config
WHERE config_key IN ('sys.account.initPasswordModify', 'sys.account.passwordValidateDays');

COMMIT;
