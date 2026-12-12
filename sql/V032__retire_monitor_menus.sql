-- 移除服务监控、缓存监控和缓存列表菜单，不修改其他监控功能或 Redis 数据。
START TRANSACTION;

DELETE FROM sys_role_menu
WHERE menu_id IN (
    SELECT menu_id FROM sys_menu
    WHERE component IN ('monitor/server/index', 'monitor/cache/index', 'monitor/cache/list')
       OR perms IN ('monitor:server:list', 'monitor:cache:list')
);

DELETE FROM sys_menu
WHERE component IN ('monitor/server/index', 'monitor/cache/index', 'monitor/cache/list')
   OR perms IN ('monitor:server:list', 'monitor:cache:list');

COMMIT;
