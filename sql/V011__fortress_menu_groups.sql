-- Apply once after V010, together with the matching frontend.
-- DML only: execute the whole file in one transaction after backing up sys_menu and sys_role_menu.
-- Existing page/button IDs, components, route names and permissions remain unchanged.
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES
(3040,'运维工作台',3000,1,'workbench','ParentView','FortressWorkbench',1,1,'M','0','0','','dashboard','admin',CURRENT_TIMESTAMP),
(3041,'资源管理',3000,2,'resources','ParentView','FortressResources',1,1,'M','0','0','','server','admin',CURRENT_TIMESTAMP),
(3042,'账号管理',3000,3,'credentials','ParentView','FortressCredentials',1,1,'M','0','0','','lock','admin',CURRENT_TIMESTAMP),
(3043,'审批中心',3000,4,'approvals','ParentView','FortressApprovalCenter',1,1,'M','0','0','','validCode','admin',CURRENT_TIMESTAMP),
(3044,'运维审计',3000,5,'audit','ParentView','FortressAudit',1,1,'M','0','0','','monitor','admin',CURRENT_TIMESTAMP);

UPDATE sys_menu SET menu_name='堡垒机' WHERE menu_id=3000;
UPDATE sys_menu SET parent_id=3040,order_num=1 WHERE menu_id=3001;
UPDATE sys_menu SET parent_id=3041,order_num=1 WHERE menu_id=3002;
UPDATE sys_menu SET parent_id=3041,order_num=2 WHERE menu_id=3004;
UPDATE sys_menu SET parent_id=3042,order_num=1 WHERE menu_id=3003;
UPDATE sys_menu SET parent_id=3043,order_num=1,path='ssh',menu_name='SSH登录审批' WHERE menu_id=3006;
UPDATE sys_menu SET parent_id=3043,order_num=2,path='database' WHERE menu_id=3008;
UPDATE sys_menu SET parent_id=3043,order_num=3,path='desktop' WHERE menu_id=3031;
UPDATE sys_menu SET parent_id=3044,order_num=1,path='ssh' WHERE menu_id=3005;
UPDATE sys_menu SET parent_id=3044,order_num=2,path='database' WHERE menu_id=3007;
UPDATE sys_menu SET parent_id=3044,order_num=3,path='desktop' WHERE menu_id=3030;

-- Add only the new parent directories of pages already assigned to each role.
-- A role owning the fortress root alone must not acquire any page or directory.
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT DISTINCT rm.role_id,m.parent_id
FROM sys_role_menu rm JOIN sys_menu m ON m.menu_id=rm.menu_id
WHERE m.menu_type='C' AND m.parent_id IN (3040,3041,3042,3043,3044)
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu existing WHERE existing.role_id=rm.role_id AND existing.menu_id=m.parent_id);
