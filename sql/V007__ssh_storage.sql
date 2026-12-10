-- Apply once after V006. Retention removes recording files, never session/command audit rows.
CREATE INDEX ix_pg_ssh_session_retention ON pg_ssh_session(state,recording_state,ended_at,id);
INSERT INTO sys_menu(menu_id,menu_name,parent_id,order_num,path,component,route_name,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
VALUES (3015,'查看录像存储状态',3005,3,'','','',1,1,'F','0','0','fortress:ssh:storage','#','admin',CURRENT_TIMESTAMP);
INSERT INTO sys_role_menu(role_id,menu_id) VALUES (1,3015);
