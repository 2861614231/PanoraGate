-- Apply after V013 with the matching frontend and backend.
-- Back up sys_menu and sys_role_menu; execute this DML in a transaction.
-- Existing protocol permissions and role mappings remain attached to the hidden legacy pages.
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES
(3050,'登录审批',3043,1,'logins','fortress/login-approvals/index','FortressLoginApprovals',1,1,'C','0','0','','validCode','admin',CURRENT_TIMESTAMP),
(3051,'会话审计',3044,1,'sessions','fortress/audit/index','FortressAuditSessions',1,1,'C','0','0','','monitor','admin',CURRENT_TIMESTAMP);

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT DISTINCT role_id,3050 FROM sys_role_menu WHERE menu_id IN (3006,3008,3031);
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT DISTINCT role_id,3051 FROM sys_role_menu WHERE menu_id IN (3005,3007,3030);

UPDATE sys_menu SET visible='1' WHERE menu_id IN (3006,3008,3031,3005,3007,3030);
UPDATE sys_menu SET order_num=2 WHERE menu_id=3046;
