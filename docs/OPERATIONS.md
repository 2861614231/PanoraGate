# 平台配置与升级

首次安装请先选 [Docker 部署](DOCKER.md) 或 [本地开发](DEVELOPMENT.md)，完成初始化后直接看[首次配置与使用](#首次配置与使用)。已有部署先看下面的停机和备份要求。

## 数据库初始化与追加升级

当前 [sql 目录](../sql/) 包含 **V001–V034**。Spring Boot 不执行迁移，也不自动跟踪版本或回退。请保留每次执行的脚本名、结果和备份位置。

| 数据库状态 | 操作 |
|---|---|
| Compose 首次启动，MySQL 数据目录全空 | MySQL 容器按文件名自动初始化，不再手动导入 |
| 自建空库 | 使用 `utf8mb4` 连接，按编号从 V001 执行到目录中的最后一份脚本 |
| 已到 V032 / V033 | V032 后依次追加 V033、V034；V033 后只追加 V034 |
| 更早的 PanoraGate 库 | 对照下表和执行记录确认已完成的版本，只按顺序补齐缺失项。无法确认时先在隔离副本核对结构和数据 |
| 已到 V034 | 不重复执行；仍须核对外置配置、密钥和前后端版本 |

**升级顺序**

1. 停接新会话，等连接、传输和后台录像任务结束，停止服务和其他写入方。先检查下方的[跨版本注意事项](#跨版本注意事项)，尤其是 V019、V023、V030。
2. 用与原版本匹配的工具[离线备份并校验](STORAGE.md#离线备份)平台库、平台文件和两份录像目录。另行保管部署配置、对应主密钥以及启用原生 SSH 时的固定主机密钥。确认恢复路径可用后再操作。
3. 按顺序执行缺失脚本。MySQL DDL 不能整体回滚；遇错立即停止，核实已提交的语句，必要时从备份恢复。不要重跑整套脚本，也不要直接对旧 `smart-monitoring` 库执行。
4. 配套更新后端、前端、反向代理和所需的原生组件。使用**原主密钥**启动，重新登录刷新菜单；用有权限和无权限的账号分别验证连接、审批、审计、录像及文件权限，见[验收清单](DEVELOPMENT.md#部署验收清单)。

### 跨版本注意事项

- **V009、V011–V014**：已执行旧 V009 的库不要重跑；未绑定凭据快照的旧 SSH 审批需重新申请。自定义菜单先核对旧父目录 3000 和目录 3040–3044。V014 合并展示登录审批和会话审计，保留协议权限，不产生跨协议授权。
- **V015、V016、V027**：字典脚本补缺，不覆盖已有键值。通过 SQL 维护后刷新字典缓存，详见[字典维护](ACCESS.md#字典维护)。
- **V019**：曾启用远程改密的环境必须先[核对旧任务与凭据锁](#移除改密后的升级注意)。V021 只恢复密码策略，不恢复改密功能。
- **V023 会删除旧事件表** `pg_ssh_event`、`pg_database_event`、`pg_desktop_event`，不会向统一表迁入历史事件。如需留查，执行前单独导出并验证可读性。旧 ClickHouse 审计与对象存储录像也不自动导入。
- **V025、V029**：不导入浏览器中的旧偏好，不回填会话成功时间；最近连接从成功建立的新会话开始记录。
- **V028**：先按[旧入口审批迁移](ACCESS.md#旧入口审批迁移)验证规则和审批人，再决定是否关闭旧开关。
- **V030**：首次启动用原主密钥验证已有托管凭据，再绑定 `kek_id`。不要用新密钥初始化旧库；轮换见 [Docker 密钥管理](DOCKER.md)。
- **V032–V034**：下线部分监控菜单，不清空 Redis。核对已有 SSH 主机指纹与 IP、端口；文件权限和桌面交换默认关闭，按需单独授权 [Web SFTP](SSH.md#web-sftp) 和[桌面交换](DESKTOP.md#剪贴板与文件传输)。

### Java 包名升级

- 使用 JDK 21 重新干净打包；启动类为 `com.panora.gate.PanoraGateApplication`，Maven `groupId` 同步为 `com.panora.gate`。绑定现有原生库的 `com.monitoring` JNI 兼容包保持不变。
- 如果使用外置 `application.yml`，请同步包名相关覆盖项：`mybatis.typeAliasesPackage` 使用 `com.panora.gate.**.domain`，自定义日志级别使用 `logging.level.com.panora.gate`。包名变更本身不要求修改 `ruoyi.*` 配置或数据库结构，仍须独立核对 SQL 版本。
- Redis 的登录会话和字典缓存携带 Java 类型名。沿用旧 Redis 的升级部署，请在停旧服务后按实例清理旧的 `login_tokens:*` 和 `sys_dict:*` 缓存，再启动新服务；用户需重新登录。不要清空共享 Redis。

### 迁移清单

| 脚本 | 内容 |
|---|---|
| [V001__platform.sql](../sql/V001__platform.sql) | 若依平台系统表与无默认密码的初始管理员 |
| [V002__fortress_resources.sql](../sql/V002__fortress_resources.sql) | 7 张独立资产、账号、堡垒机角色、成员与授权表，复合外键及唯一约束 |
| [V003__fortress_menus.sql](../sql/V003__fortress_menus.sql) | 运维管理、我的资产、资产管理、托管账号、资源授权菜单及写权限 |
| [V004__ssh_sessions.sql](../sql/V004__ssh_sessions.sql) | SSH 主机指纹、入口策略、审批、会话及命令审计 |
| [V005__ssh_menus.sql](../sql/V005__ssh_menus.sql) | SSH 会话、审批、全部审计与关闭权限 |
| [V006__ssh_native_entry.sql](../sql/V006__ssh_native_entry.sql) | 会话入口 WEB/NATIVE 标识；历史记录默认为 WEB |
| [V007__ssh_storage.sql](../sql/V007__ssh_storage.sql) | 录像保留查询索引及独立存储状态查看权限 |
| [V008__database_web.sql](../sql/V008__database_web.sql) | 数据库策略、审批、独立会话/事件表及审计菜单权限 |
| [V009__ssh_approval_target_version.sql](../sql/V009__ssh_approval_target_version.sql) | 将 SSH 登录审批绑定到目标凭据快照 |
| [V010__desktop_sessions.sql](../sql/V010__desktop_sessions.sql) | 入口协议扩展 RDP/VNC，桌面策略、审批、会话、事件及菜单权限 |
| [V011__fortress_menu_groups.sql](../sql/V011__fortress_menu_groups.sql) | 堡垒机五组目录、既有页面归类及最小父目录授权；保留页面和按钮权限 |
| [V012__fortress_top_level_menus.sql](../sql/V012__fortress_top_level_menus.sql) | 五组提升为一级目录，停用空的堡垒机外层；保留页面地址及全部角色关联 |
| [V013__fortress_rules_and_command_approvals.sql](../sql/V013__fortress_rules_and_command_approvals.sql) | 规则组、全局规则、角色绑定、敏感命令审批、审核人快照字段及规则/命令审批菜单 |
| [V014__unified_approval_audit_menus.sql](../sql/V014__unified_approval_audit_menus.sql) | 合并登录审批和会话审计菜单，保留旧菜单权限及角色绑定 |
| [V015__fortress_rule_dictionaries.sql](../sql/V015__fortress_rule_dictionaries.sql) | 初始化 15 类规则字典和协议命令模板，保留已有标签、排序和状态 |
| [V016__fortress_system_type_dictionary.sql](../sql/V016__fortress_system_type_dictionary.sql) | 初始化资产系统类型字典的 Linux / Windows，保留已有字典和资产值 |
| [V017__fortress_host_management.sql](../sql/V017__fortress_host_management.sql) | 主机资源管理 |
| [V018__fortress_shared_ip_grants.sql](../sql/V018__fortress_shared_ip_grants.sql) | 共享 IP 授权 |
| [V019__retire_password_management_menus.sql](../sql/V019__retire_password_management_menus.sql) | 移除旧改密菜单、角色权限和登录提示配置；保留历史数据 |
| [V020__fortress_manual_login_grants.sql](../sql/V020__fortress_manual_login_grants.sql) | 允许授权记录的账号为空，表示独立的手动登录授权；补充入口外键 |
| [V021__restore_password_policy.sql](../sql/V021__restore_password_policy.sql) | 恢复历史数据库中的密码策略字典；不恢复改密接口或远端改密 |
| [V022__untyped_rule_groups.sql](../sql/V022__untyped_rule_groups.sql) | 移除规则组类型，保留已有规则项的类型和角色绑定；部署新版规则管理前执行一次 |
| [V023__unified_session_audit.sql](../sql/V023__unified_session_audit.sql) | 创建公共审计表并删除 SSH、数据库和桌面的旧事件表，不迁移旧事件；部署新版前停写执行 |
| [V024__protocol_plugin_registration.sql](../sql/V024__protocol_plugin_registration.sql) | 移除资产入口的固定协议枚举约束，协议由后端注册表校验；现有资产与审计数据不修改 |
| [V025__host_terminal_workspace.sql](../sql/V025__host_terminal_workspace.sql) | 按用户保存终端偏好、命令片段和收藏；SSH 会话增加成功连接时间，用于最近连接 |
| [V026__workbench_terminal_menu.sql](../sql/V026__workbench_terminal_menu.sql) | 运维工作台增加「运维终端」菜单，并继承「我的资产」的角色授权 |
| [V027__fortress_audit_dictionaries.sql](../sql/V027__fortress_audit_dictionaries.sql) | 新增审计事件阶段和结果字典，可在字典管理中维护显示标签；不修改审计记录 |
| [V028__fortress_approval_windows.sql](../sql/V028__fortress_approval_windows.sql) | 登录审批增加授权时段和使用次数等信息 |
| [V029__terminal_protocol_recents.sql](../sql/V029__terminal_protocol_recents.sql) | 数据库和远程桌面会话记录成功连接时间，用于运维终端的最近连接 |
| [V030__credential_key_state.sql](../sql/V030__credential_key_state.sql) | 单一当前主密钥标识与认证校验记录（不保存主密钥），升级时必须使用原主密钥 |
| [V031__schema_comments.sql](../sql/V031__schema_comments.sql) | 补齐业务表和字段注释 |
| [V032__retire_monitor_menus.sql](../sql/V032__retire_monitor_menus.sql) | 删除服务监控、缓存监控、缓存列表菜单及其角色授权 |
| [V033__web_sftp.sql](../sql/V033__web_sftp.sql) | 资源授权的文件权限、WEB_SFTP 会话类型和文件审计；存量授权默认关闭 |
| [V034__desktop_exchange.sql](../sql/V034__desktop_exchange.sql) | 桌面账号的剪贴板上传、剪贴板下载和 RDP 交换盘授权，均默认关闭 |

## 首次配置与使用

1. **分配菜单**：在「系统管理 → 角色管理」给平台用户分配需要的目录、页面和按钮。普通运维用户通常从「运维工作台 → 我的资产」或「运维终端」进入。平台角色只决定可见页面和可执行的管理操作。
2. **建主机与入口**：在「资源管理 → 资产管理」选择「新增主机」，填写名称和 IPv4 / IPv6 地址，选择主机协议、确认端口，点击「保存并继续」。更换 IP 后须核对新 IP 的授权。每个入口对应一种协议，已有入口不能直接更改协议。SSH 文件功能还须登记可信指纹。
3. **选登录方式**：在「账号管理 → 托管账号」维护目标账号和协议参数；MySQL / PostgreSQL 需要初始数据库。可以不保存密码，连接时再输入。编辑时密码留空保留原值，不会清空；托管账号不能跨入口移动或共享。手动输入账号密码是另一种授权。
4. **授权目标**：在「资源管理 → 资源授权」选择堡垒机角色，在「用户授权」添加成员，在「资产授权」选择入口、指定 IP 或全部 IP、托管账号或手动登录。管理员也不例外。只在需要时开启文件、剪贴板或交换盘权限。
5. **配置策略**：在「资源管理 → 规则管理」维护规则，按需在角色的「规则授权」绑定。先用普通用户验证登录时段、审批人和命令限制，见[授权与审批](ACCESS.md)。
6. **连接并复核**：用户重新登录，选择资产和账号，按需在「审批中心 → 登录审批」跟踪申请。连接后在「运维审计 → 会话审计」按协议查看记录。工作台的分组、收藏和最近连接不赋予额外权限。

### 常见问题

| 现象 | 先检查 |
|---|---|
| 看不到页面 | 平台角色是否有目录及页面权限，菜单变更后是否重新登录 |
| 看得到页面但没有目标或账号 | 堡垒机成员、角色和资产是否启用，入口、IP 与账号是否在同一条有效授权内 |
| 能登录但不能传文件 | SSH 指纹、根目录与操作权限；桌面检查账号方向授权、目标重定向策略，VNC 另查同机 SSH 授权 |
| 查看不到他人会话或不能关闭 | 查看全部和关闭他人会话是独立的协议权限，统一菜单不合并这些权限 |

删除资产会连带删除其 IP、入口、托管账号和关联授权。单删入口须先删除其账号，单删 IP 须先更换引用它的默认 IP。删除角色会清理成员和授权。历史审计不随资产删除。

## 凭据与备份恢复

`PANORAGATE_CREDENTIAL_MASTER_KEY` 是 16 个密码学随机字节的 Base64 编码，与 Token 签名密钥分别生成。主密钥缺失或格式不符时启动失败。不要把主密钥写入源代码或跟随数据库备份存放在同一处。

每个账号随机生成独立 SM4 数据密钥，密码、参数和数据密钥分别使用 SM4-GCM 加密。版本标记为 `pg1:`；认证数据绑定账号 ID 与字段用途，防止密文跨账号或跨字段替换。查询响应不包含密文、密钥或解密参数。

Docker 部署提供离线手动轮换命令。V030 记录单一当前 `kek_id` 与认证密文检查；一次事务内验证全部托管凭据并重包 DEK，不修改密码和参数密文。主密钥文件原子切换，受保护的待处理日志支持数据库提交后、文件切换前的中断恢复。操作步骤、备份要求和失败处置见 [Docker 部署与密钥管理](DOCKER.md)。不得直接替换主密钥来“轮换”。历史明文或旧版固定密钥密文不会自动解密。

只有数据库而没有对应主密钥，无法恢复托管凭据。数据库也不包含本地录像。请按[隔离恢复演练](STORAGE.md#隔离恢复演练)验证数据库、密钥、两份录像和平台文件能配套使用。

## 移除改密后的升级注意

若旧版曾启用改密，升级前先用旧版本核对此前结果不明的操作，结束所有未完成的改密任务并确认没有遗留凭据锁（若存在 `pg_password_change_guard` 表，其记录数应为 0）。停写备份后按顺序执行 V019 和其余缺失迁移，再部署新后端与前端并重新登录。V019 不删除历史表和任何密码，不会修改远端账号。旧表不再被免费版使用。若不需保留在库中，且确认没有依赖这些表的旧版/商业版服务或任务，可在停写、备份历史数据后手动执行 [旧改密表清理 SQL](../deploy/sql/drop_legacy_password_change_tables.sql)。该脚本只清理 `pg_password_change`、`pg_password_change_event` 和 `pg_password_change_guard`，锁表非空时不清理；新库无须执行。

编辑托管账号只更新 PanoraGate 保存的凭据，不修改远端密码。
