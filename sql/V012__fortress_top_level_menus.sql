-- Apply once after V011. DML only: back up sys_menu / sys_role_menu and execute in one transaction.
-- Promote the five directories to native top-level Layout routes, keeping page URLs unchanged.
UPDATE sys_menu SET parent_id=0,path='fortress/workbench',component=NULL WHERE menu_id=3040;
UPDATE sys_menu SET parent_id=0,path='fortress/resources',component=NULL WHERE menu_id=3041;
UPDATE sys_menu SET parent_id=0,path='fortress/credentials',component=NULL WHERE menu_id=3042;
UPDATE sys_menu SET parent_id=0,path='fortress/approvals',component=NULL WHERE menu_id=3043;
UPDATE sys_menu SET parent_id=0,path='fortress/audit',component=NULL WHERE menu_id=3044;

-- Keep the existing platform directories after the promoted business directories.
UPDATE sys_menu SET order_num=order_num+5 WHERE menu_id IN (1,2) AND parent_id=0;

-- Retain the old identifier and role mappings for reference, but retire the empty wrapper.
-- All existing page/button IDs, paths, permissions and role assignments remain unchanged.
UPDATE sys_menu SET visible='1',status='1' WHERE menu_id=3000;
