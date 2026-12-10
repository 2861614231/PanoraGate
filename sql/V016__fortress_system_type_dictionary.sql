-- PanoraGate V016: asset operating system dictionary (MySQL 8).
-- Run after V015 in a transaction. Existing dictionary labels/order/status and assets are preserved.
SET NAMES utf8mb4;

INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '堡垒机系统类型','fortress_system_type','0','admin',NOW(),'资产系统分类；初始提供 Linux、Windows，连接能力由入口协议决定。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_system_type');

INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,'fortress_system_type','0','N','admin',NOW(),'资产系统类型；标签、排序和数据项状态可在字典管理中维护。'
FROM (
  SELECT 10 AS dict_sort,'Linux' AS dict_label,'linux' AS dict_value
  UNION ALL SELECT 20 AS dict_sort,'Windows' AS dict_label,'windows' AS dict_value
) seed
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type='fortress_system_type' AND d.dict_value=seed.dict_value);
