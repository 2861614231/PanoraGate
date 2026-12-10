-- 仅供仍保留旧改密表的 MySQL 数据库手动清理，不属于常规迁移。
-- 在同一连接选中目标库并完整执行本文件；执行前停写、备份三张表及其历史数据，
-- 确认不再有依赖这些表的旧版/商业版服务或任务，且旧改密任务已处理完毕。删表会一并删除历史记录。

-- 没有锁表时允许清理；如果锁表读取失败，保留 NULL 以阻止清理。
SET @pg_legacy_password_guard_busy = NULL;
SET @pg_legacy_password_guard_sql = IF(
    EXISTS (
        SELECT 1 FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'pg_password_change_guard'
    ),
    'SELECT EXISTS (SELECT 1 FROM `pg_password_change_guard`) INTO @pg_legacy_password_guard_busy',
    'SET @pg_legacy_password_guard_busy = 0'
);
PREPARE pg_legacy_password_guard_check FROM @pg_legacy_password_guard_sql;
EXECUTE pg_legacy_password_guard_check;
DEALLOCATE PREPARE pg_legacy_password_guard_check;

-- 保持外键检查开启；先列出依赖任务主表的从表。
SET @pg_legacy_password_drop_sql = CASE
    WHEN DATABASE() IS NULL THEN
        'SELECT ''未清理：请先选中 PanoraGate 数据库。'' AS cleanup_status'
    WHEN @@SESSION.foreign_key_checks = 0 THEN
        'SELECT ''未清理：当前连接未启用外键检查。'' AS cleanup_status'
    WHEN @pg_legacy_password_guard_busy IS NULL THEN
        'SELECT ''未清理：未能检查旧版改密凭据锁。'' AS cleanup_status'
    WHEN @pg_legacy_password_guard_busy = 1 THEN
        'SELECT ''未清理：旧版改密凭据锁表仍有记录，请先核对旧任务。'' AS cleanup_status'
    ELSE
        'DROP TABLE IF EXISTS `pg_password_change_event`, `pg_password_change_guard`, `pg_password_change`'
END;
PREPARE pg_legacy_password_drop FROM @pg_legacy_password_drop_sql;
EXECUTE pg_legacy_password_drop;
DEALLOCATE PREPARE pg_legacy_password_drop;
