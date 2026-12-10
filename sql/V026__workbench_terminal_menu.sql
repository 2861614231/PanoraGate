INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES (3052,'运维终端',3040,2,'terminal',NULL,'FortressWorkbenchTerminal',1,1,'C','0','0','fortress:target:list','monitor','admin',CURRENT_TIMESTAMP);

INSERT INTO sys_role_menu(role_id,menu_id)
SELECT role_id,3052 FROM sys_role_menu WHERE menu_id=3001;
