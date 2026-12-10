INSERT INTO sys_dict_data (dict_sort,dict_label,dict_value,dict_type,status,is_default,create_by,create_time,remark)
SELECT 50,'密码策略','PASS','fortress_rule_type','0','N','admin',CURRENT_TIMESTAMP,'密码强度策略定义；不执行远端密码修改'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_type='fortress_rule_type' AND dict_value='PASS');

UPDATE sys_dict_data
SET status='0', dict_label='密码策略', dict_sort=50
WHERE dict_type='fortress_rule_type' AND dict_value='PASS';
