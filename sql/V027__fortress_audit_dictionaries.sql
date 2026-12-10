-- PanoraGate V027: audit event phase and outcome dictionaries (MySQL 8).
-- Run after V026 in a transaction. Existing dictionary entries and audit events are preserved.
SET NAMES utf8mb4;

INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '审计事件阶段','fortress_audit_phase','0','admin',NOW(),'命令审计和会话事件的阶段显示标签。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_audit_phase');

INSERT INTO sys_dict_type (dict_name,dict_type,status,create_by,create_time,remark)
SELECT '审计事件结果','fortress_audit_outcome','0','admin',NOW(),'命令审计和会话事件的结果显示标签。'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type='fortress_audit_outcome');

INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time)
SELECT seed.dict_sort,seed.dict_label,seed.dict_value,seed.dict_type,'0','N','admin',NOW()
FROM (
  SELECT 10 AS dict_sort,'执行尝试' AS dict_label,'ATTEMPT' AS dict_value,'fortress_audit_phase' AS dict_type
  UNION ALL SELECT 20,'执行结果','RESULT','fortress_audit_phase'
  UNION ALL SELECT 30,'已记录','RECORDED','fortress_audit_phase'
  UNION ALL SELECT 40,'已拦截','BLOCKED','fortress_audit_phase'
  UNION ALL SELECT 50,'生命周期','LIFECYCLE','fortress_audit_phase'
  UNION ALL SELECT 10,'成功','SUCCEEDED','fortress_audit_outcome'
  UNION ALL SELECT 20,'失败','FAILED','fortress_audit_outcome'
  UNION ALL SELECT 30,'无法判定','UNKNOWN','fortress_audit_outcome'
  UNION ALL SELECT 40,'已拒绝','DENIED','fortress_audit_outcome'
) seed
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data d WHERE d.dict_type=seed.dict_type AND d.dict_value=seed.dict_value);
