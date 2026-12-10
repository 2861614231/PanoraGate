-- Apply once after V002. Platform menu permissions are distinct from fortress resource grants.
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES
(3000,'运维管理',0,0,'fortress',NULL,'Fortress',1,1,'M','0','0','','server','admin',CURRENT_TIMESTAMP),
(3001,'我的资产',3000,1,'targets','fortress/targets/index','FortressTargets',1,1,'C','0','0','fortress:target:list','list','admin',CURRENT_TIMESTAMP),
(3002,'资产管理',3000,2,'assets','fortress/assets/index','FortressAssets',1,1,'C','0','0','fortress:asset:list','server','admin',CURRENT_TIMESTAMP),
(3003,'托管账号',3000,3,'accounts','fortress/accounts/index','FortressAccounts',1,1,'C','0','0','fortress:account:list','lock','admin',CURRENT_TIMESTAMP),
(3004,'资源授权',3000,4,'roles','fortress/roles/index','FortressRoles',1,1,'C','0','0','fortress:role:list','peoples','admin',CURRENT_TIMESTAMP),
(3010,'管理资产与入口',3002,1,'','','',1,1,'F','0','0','fortress:asset:edit','#','admin',CURRENT_TIMESTAMP),
(3011,'管理托管账号',3003,1,'','','',1,1,'F','0','0','fortress:account:edit','#','admin',CURRENT_TIMESTAMP),
(3012,'管理资源授权',3004,1,'','','',1,1,'F','0','0','fortress:role:edit','#','admin',CURRENT_TIMESTAMP);

-- Initial platform admin can manage resources. It still needs explicit fortress membership and grants to use them.
INSERT INTO sys_role_menu(role_id,menu_id) SELECT 1,menu_id FROM sys_menu WHERE menu_id IN (3000,3001,3002,3003,3004,3010,3011,3012);
