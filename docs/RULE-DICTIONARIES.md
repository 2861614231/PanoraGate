# 规则字典维护

规则表单选项与命令快捷模板保存在 MySQL 的 `sys_dict_type`、`sys_dict_data`，通过既有字典接口和 Redis 缓存读取。规则本身仍保存在原有规则表中。规则管理列表、编辑弹窗和角色规则组绑定使用相同的规则类型标签。

在“系统管理 → 字典管理”搜索“堡垒机”，点击对应字典进入数据维护。当前初始化 15 类字典、86 个数据项：

| 内容 | 字典类型 |
|---|---|
| 规则类型 | `fortress_rule_type` |
| 命令适用协议 | `fortress_command_protocol` |
| 匹配方式 | `fortress_rule_match_mode` |
| 登录星期 | `fortress_rule_weekday` |
| 推荐时区 | `fortress_rule_timezone` |
| 日期限制方式 | `fortress_rule_date_mode` |
| 密码快捷特殊字符 | `fortress_rule_special_char` |
| SSH 常用 / 高危命令 | `fortress_command_ssh_common` / `fortress_command_ssh_danger` |
| MySQL 常用 / 高危命令 | `fortress_command_mysql_common` / `fortress_command_mysql_danger` |
| PostgreSQL 常用 / 高危命令 | `fortress_command_postgresql_common` / `fortress_command_postgresql_danger` |
| Redis 常用 / 高危命令 | `fortress_command_redis_common` / `fortress_command_redis_danger` |

每条命令是一个普通字典项，无须编辑 JSON。例如在 SSH 常用命令中新增：数据标签“查看目录大小”，数据键值 `du -sh`，状态“正常”，排序 10。白名单规则选择 SSH 后显示该快捷按钮，点击后添加的实际命令为 `du -sh`。黑名单和敏感命令审批使用对应协议的高危命令；模板需要用户选入规则并保存后才参与判定。

标签、排序和数据项状态可在后台维护。规则类型、命令协议、匹配方式、星期和日期模式的键值必须对应已实现的处理逻辑；前端过滤未知能力，后端继续校验规则内容。新增 RDP 等字典值不会自动增加命令审计能力。星期值为 1 至 7；快捷特殊字符每项一个字符。时区和特殊字符范围仍支持在规则表单输入。

进入页面和每次打开编辑弹窗时重新读取字典，后台维护后重新打开弹窗即可生效。失败会显示错误和重试按钮，空字典不会回退到前端预置选项。数据项停用后不能新选；已保存规则中的值继续显示并保留，缺失标签时显示原键值与停用提示。停用字典项只影响候选选项，不会停用已保存的安全规则；要改变执行策略，应编辑对应规则。

## 升级

已执行 V014 的环境备份这两张字典表后，在事务中执行 `sql/V015__fortress_rule_dictionaries.sql`。新空库按 V001 至 V015 的顺序初始化。V015 只补充缺失的类型和键值，不覆盖现有标签、排序或停用状态；手动删除的预置键值会在再次执行时被补回。

更新前端源码或 `dist` 并刷新页面即可；本批复用已有后端字典接口。若通过 SQL 直接维护了已缓存字典，需要在字典管理中刷新缓存；通过后台正常新增、修改、删除数据项时，既有服务自动更新该字典缓存。

2026-11-24 本机独立 `panoragate` 库已执行 V015 并校验 15 类、86 项。无须再次执行本机迁移。执行前快照位于目标 `.local/runtime/pre-v015-dictionaries-20261124-173927.sql`，实际路径以迁移工作区的 `database-backup-path.txt` 为准。
