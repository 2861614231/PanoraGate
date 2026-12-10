-- Apply once after V004.
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES
(3005,'SSH会话',3000,5,'sessions','fortress/sessions/index','FortressSessions',1,1,'C','0','0','fortress:target:list','monitor','admin',CURRENT_TIMESTAMP),
(3006,'登录审批',3000,6,'approvals','fortress/approvals/index','FortressApprovals',1,1,'C','0','0','fortress:ssh:approve','validCode','admin',CURRENT_TIMESTAMP),
(3013,'查看全部SSH审计',3005,1,'','','',1,1,'F','0','0','fortress:ssh:audit','#','admin',CURRENT_TIMESTAMP),
(3014,'关闭全部SSH会话',3005,2,'','','',1,1,'F','0','0','fortress:ssh:close','#','admin',CURRENT_TIMESTAMP);
INSERT INTO sys_role_menu(role_id,menu_id) SELECT 1,menu_id FROM sys_menu WHERE menu_id IN (3005,3006,3013,3014);
