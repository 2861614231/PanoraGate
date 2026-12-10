-- PanoraGate V015: fortress rule dictionaries (MySQL 8).
-- Run after V014 in a transaction. Inserts only missing types and values; existing labels/status/order are preserved.
-- Dictionary changes affect form choices, not already saved rule policies.
SET NAMES utf8mb4;

-- 堡垒机规则类型
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机规则类型','fortress_rule_type','0','admin',NOW(),'仅维护已实现规则的标签、排序与状态；新增执行类型需开发适配。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_rule_type');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_rule_type','0','N','admin',NOW(),'仅维护已实现规则的标签、排序与状态；新增执行类型需开发适配。'
FROM (
  SELECT 10 AS dict_sort,'命令黑名单' AS dict_label,'COMMAND_BLACKLIST' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'命令白名单' AS dict_label,'COMMAND_WHITELIST' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'敏感命令审批' AS dict_label,'COMMAND_APPROVAL' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'登录审批' AS dict_label,'SESSION_APPROVAL' AS dict_value
  UNION ALL SELECT 50 AS dict_sort,'密码策略' AS dict_label,'PASS' AS dict_value
  UNION ALL SELECT 60 AS dict_sort,'日期限制' AS dict_label,'DATE' AS dict_value
  UNION ALL SELECT 70 AS dict_sort,'星期限制' AS dict_label,'CYCLE' AS dict_value
  UNION ALL SELECT 80 AS dict_sort,'时段限制' AS dict_label,'TIME' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_rule_type' AND d.dict_value=seed.dict_value);

-- 堡垒机命令协议
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机命令协议','fortress_command_protocol','0','admin',NOW(),'命令规则支持的协议；RDP/VNC 不适用命令模式。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_protocol');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_protocol','0','N','admin',NOW(),'命令规则支持的协议；RDP/VNC 不适用命令模式。'
FROM (
  SELECT 10 AS dict_sort,'SSH' AS dict_label,'ssh' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'MySQL' AS dict_label,'mysql' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'PostgreSQL' AS dict_label,'postgresql' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'Redis' AS dict_label,'redis' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_protocol' AND d.dict_value=seed.dict_value);

-- 堡垒机命令匹配方式
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机命令匹配方式','fortress_rule_match_mode','0','admin',NOW(),'键值对应后端已实现的匹配算法。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_rule_match_mode');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_rule_match_mode','0','N','admin',NOW(),'键值对应后端已实现的匹配算法。'
FROM (
  SELECT 10 AS dict_sort,'包含匹配' AS dict_label,'contains' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'前缀匹配' AS dict_label,'prefix' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'正则匹配' AS dict_label,'regex' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_rule_match_mode' AND d.dict_value=seed.dict_value);

-- 堡垒机登录星期
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机登录星期','fortress_rule_weekday','0','admin',NOW(),'键值 1 至 7 对应星期一至星期日。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_rule_weekday');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_rule_weekday','0','N','admin',NOW(),'键值 1 至 7 对应星期一至星期日。'
FROM (
  SELECT 10 AS dict_sort,'周一' AS dict_label,'1' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'周二' AS dict_label,'2' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'周三' AS dict_label,'3' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'周四' AS dict_label,'4' AS dict_value
  UNION ALL SELECT 50 AS dict_sort,'周五' AS dict_label,'5' AS dict_value
  UNION ALL SELECT 60 AS dict_sort,'周六' AS dict_label,'6' AS dict_value
  UNION ALL SELECT 70 AS dict_sort,'周日' AS dict_label,'7' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_rule_weekday' AND d.dict_value=seed.dict_value);

-- 堡垒机规则时区
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机规则时区','fortress_rule_timezone','0','admin',NOW(),'推荐时区；规则表单仍允许输入有效 IANA 时区。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_rule_timezone');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_rule_timezone','0','N','admin',NOW(),'推荐时区；规则表单仍允许输入有效 IANA 时区。'
FROM (
  SELECT 10 AS dict_sort,'Asia/Shanghai' AS dict_label,'Asia/Shanghai' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'UTC' AS dict_label,'UTC' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'Asia/Hong_Kong' AS dict_label,'Asia/Hong_Kong' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'Asia/Tokyo' AS dict_label,'Asia/Tokyo' AS dict_value
  UNION ALL SELECT 50 AS dict_sort,'Europe/London' AS dict_label,'Europe/London' AS dict_value
  UNION ALL SELECT 60 AS dict_sort,'America/New_York' AS dict_label,'America/New_York' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_rule_timezone' AND d.dict_value=seed.dict_value);

-- 堡垒机日期限制方式
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机日期限制方式','fortress_rule_date_mode','0','admin',NOW(),'键值对应已实现的日期判定方式。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_rule_date_mode');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_rule_date_mode','0','N','admin',NOW(),'键值对应已实现的日期判定方式。'
FROM (
  SELECT 10 AS dict_sort,'禁止登录' AS dict_label,'deny' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'允许登录' AS dict_label,'allow' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_rule_date_mode' AND d.dict_value=seed.dict_value);

-- 堡垒机密码特殊字符
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机密码特殊字符','fortress_rule_special_char','0','admin',NOW(),'密码表单的快捷字符，每项一个字符；仍允许手动输入字符范围。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_rule_special_char');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_rule_special_char','0','N','admin',NOW(),'密码表单的快捷字符，每项一个字符；仍允许手动输入字符范围。'
FROM (
  SELECT 10 AS dict_sort,'!' AS dict_label,'!' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'@' AS dict_label,'@' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'#' AS dict_label,'#' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'$' AS dict_label,'$' AS dict_value
  UNION ALL SELECT 50 AS dict_sort,'%' AS dict_label,'%' AS dict_value
  UNION ALL SELECT 60 AS dict_sort,'^' AS dict_label,'^' AS dict_value
  UNION ALL SELECT 70 AS dict_sort,'&' AS dict_label,'&' AS dict_value
  UNION ALL SELECT 80 AS dict_sort,'*' AS dict_label,'*' AS dict_value
  UNION ALL SELECT 90 AS dict_sort,'(' AS dict_label,'(' AS dict_value
  UNION ALL SELECT 100 AS dict_sort,')' AS dict_label,')' AS dict_value
  UNION ALL SELECT 110 AS dict_sort,'-' AS dict_label,'-' AS dict_value
  UNION ALL SELECT 120 AS dict_sort,'_' AS dict_label,'_' AS dict_value
  UNION ALL SELECT 130 AS dict_sort,'=' AS dict_label,'=' AS dict_value
  UNION ALL SELECT 140 AS dict_sort,'+' AS dict_label,'+' AS dict_value
  UNION ALL SELECT 150 AS dict_sort,'[' AS dict_label,'[' AS dict_value
  UNION ALL SELECT 160 AS dict_sort,']' AS dict_label,']' AS dict_value
  UNION ALL SELECT 170 AS dict_sort,'{' AS dict_label,'{' AS dict_value
  UNION ALL SELECT 180 AS dict_sort,'}' AS dict_label,'}' AS dict_value
  UNION ALL SELECT 190 AS dict_sort,';' AS dict_label,';' AS dict_value
  UNION ALL SELECT 200 AS dict_sort,':' AS dict_label,':' AS dict_value
  UNION ALL SELECT 210 AS dict_sort,',' AS dict_label,',' AS dict_value
  UNION ALL SELECT 220 AS dict_sort,'.' AS dict_label,'.' AS dict_value
  UNION ALL SELECT 230 AS dict_sort,'?' AS dict_label,'?' AS dict_value
  UNION ALL SELECT 240 AS dict_sort,'/' AS dict_label,'/' AS dict_value
  UNION ALL SELECT 250 AS dict_sort,'~' AS dict_label,'~' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_rule_special_char' AND d.dict_value=seed.dict_value);

-- 堡垒机 SSH 常用命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 SSH 常用命令','fortress_command_ssh_common','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_ssh_common');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_ssh_common','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'ls' AS dict_label,'ls' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'pwd' AS dict_label,'pwd' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'whoami' AS dict_label,'whoami' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'df -h' AS dict_label,'df -h' AS dict_value
  UNION ALL SELECT 50 AS dict_sort,'uptime' AS dict_label,'uptime' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_ssh_common' AND d.dict_value=seed.dict_value);

-- 堡垒机 SSH 高危命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 SSH 高危命令','fortress_command_ssh_danger','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_ssh_danger');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_ssh_danger','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'rm -rf' AS dict_label,'rm -rf' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'shutdown' AS dict_label,'shutdown' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'reboot' AS dict_label,'reboot' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'mkfs' AS dict_label,'mkfs' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_ssh_danger' AND d.dict_value=seed.dict_value);

-- 堡垒机 MySQL 常用命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 MySQL 常用命令','fortress_command_mysql_common','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_mysql_common');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_mysql_common','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'SELECT' AS dict_label,'SELECT' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'SHOW' AS dict_label,'SHOW' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'EXPLAIN' AS dict_label,'EXPLAIN' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_mysql_common' AND d.dict_value=seed.dict_value);

-- 堡垒机 MySQL 高危命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 MySQL 高危命令','fortress_command_mysql_danger','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_mysql_danger');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_mysql_danger','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'DROP' AS dict_label,'DROP' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'TRUNCATE' AS dict_label,'TRUNCATE' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'DELETE' AS dict_label,'DELETE' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'GRANT' AS dict_label,'GRANT' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_mysql_danger' AND d.dict_value=seed.dict_value);

-- 堡垒机 PostgreSQL 常用命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 PostgreSQL 常用命令','fortress_command_postgresql_common','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_postgresql_common');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_postgresql_common','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'SELECT' AS dict_label,'SELECT' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'SHOW' AS dict_label,'SHOW' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'EXPLAIN' AS dict_label,'EXPLAIN' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_postgresql_common' AND d.dict_value=seed.dict_value);

-- 堡垒机 PostgreSQL 高危命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 PostgreSQL 高危命令','fortress_command_postgresql_danger','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_postgresql_danger');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_postgresql_danger','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'DROP' AS dict_label,'DROP' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'TRUNCATE' AS dict_label,'TRUNCATE' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'DELETE' AS dict_label,'DELETE' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'ALTER ROLE' AS dict_label,'ALTER ROLE' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_postgresql_danger' AND d.dict_value=seed.dict_value);

-- 堡垒机 Redis 常用命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 Redis 常用命令','fortress_command_redis_common','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_redis_common');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_redis_common','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'GET' AS dict_label,'GET' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'MGET' AS dict_label,'MGET' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'INFO' AS dict_label,'INFO' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'TTL' AS dict_label,'TTL' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_redis_common' AND d.dict_value=seed.dict_value);

-- 堡垒机 Redis 高危命令
INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机 Redis 高危命令','fortress_command_redis_danger','0','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_command_redis_danger');
INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_command_redis_danger','0','N','admin',NOW(),'数据标签为按钮显示名称，数据键值为实际添加的命令；模板不会自动成为拦截规则。'
FROM (
  SELECT 10 AS dict_sort,'FLUSHALL' AS dict_label,'FLUSHALL' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'FLUSHDB' AS dict_label,'FLUSHDB' AS dict_value
  UNION ALL SELECT 30 AS dict_sort,'SHUTDOWN' AS dict_label,'SHUTDOWN' AS dict_value
  UNION ALL SELECT 40 AS dict_sort,'CONFIG SET' AS dict_label,'CONFIG SET' AS dict_value
) seed WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_command_redis_danger' AND d.dict_value=seed.dict_value);
