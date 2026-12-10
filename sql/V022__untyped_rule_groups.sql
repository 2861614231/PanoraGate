ALTER TABLE pg_fortress_rule_group
  DROP INDEX uq_pg_rule_group_name_type,
  DROP INDEX ix_pg_rule_group_type,
  DROP COLUMN rule_type;
