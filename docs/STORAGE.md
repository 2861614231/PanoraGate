# 审计与本地录像存储

备份一套可恢复的部署，需要平台 MySQL、SSH 录像、桌面录像、平台文件和与数据库配套的凭据主密钥。**主密钥和部署配置分开保管，不在备份工具的输出中。** Redis 缓存、业务目标库和远端文件不在备份范围内。

## 数据划分

| 内容 | 存储位置 | 保留与回放 |
|---|---|---|
| SSH 会话快照 | MySQL pg_ssh_session | 保留历史，不随录像清理删除 |
| SSH、数据库和桌面的审计事件 | MySQL pg_fortress_audit_event | 仅有 V023 后新增的事件；不随录像清理删除 |
| Web SFTP 文件操作 | MySQL `pg_sftp_event` | 路径、操作、结果、字节数等；不保存文件内容 |
| 数据库网页会话快照 | MySQL `pg_database_session` | 回放由统一命令事件重建，不产生 SSH 录像文件 |
| 完整终端输出与尺寸事件 | 本地 UUID.cast | 可配置到期删除，默认关闭 |
| RDP/VNC 会话、审批和策略 | MySQL pg_desktop_session 等 | 保留会话与录像状态 |
| RDP/VNC 画面录像 | 私有本地协议 / UUID 任务目录及 MP4；兼容旧 SMRR | READY 可回放，RECOVERED 明确标注片段；不自动到期清理 |
| 登录态与缓存 | Redis | 不承担审计或录像持久化 |

**SSH** 的 cast 记录终端输出和尺寸变化，不单独录制按键。先写入并同步磁盘，再交付输出；写入或配额检查失败会终止会话。目录内所有普通文件均计入总量；清理只定位已结束会话的 UUID.cast，不自动删除孤立文件。

**桌面**源日志保存画面和输入元数据，采用有界队列异步写入，不保证每帧交付前已经刷盘。异常退出可能丢失尾部。备份应包含任务清单、源日志、恢复副本及 MP4，不能只复制视频文件。**RDP 临时交换盘不是录像目录**，会话断开后清理。

录像目录应是专用持久化目录，不应包含其他应用文件；桌面目录允许受控的协议 / UUID 任务子目录，源日志、恢复副本和编码输出一起计入配额。详见[网页桌面](DESKTOP.md)。目录路径及文件拒绝符号链接、Windows junction 等重解析路径，不能放在平台公共文件目录或 nginx 静态目录。应用使用 .panoragate.lock 的字节范围锁独占目录；第二个实例或离线备份任务发现占用时失败。当前仍是单节点设计，不支持多个应用共同写入同一录像目录。Windows 部署还需限制该目录的读取及修改 ACL；服务账号、SYSTEM 和 Administrators 以外的账户不应获得权限。

## 容量与保留配置

以下变量针对 SSH 录像，默认值来自后端应用配置。Compose 只传递 `compose.yml` 中显式映射的变量；未映射的参数仅写入宿主机 `.env` 不会生效。桌面配额单独配置。

| 环境变量 | 默认值 | 含义 |
|---|---|---|
| PANORAGATE_SSH_RECORDING_MAX_BYTES | 104857600 | 每会话 100 MiB |
| PANORAGATE_SSH_RECORDING_TOTAL_MAX_BYTES | 10737418240 | 目录总量 10 GiB，0 表示关闭总量限制 |
| PANORAGATE_SSH_RECORDING_MIN_FREE_BYTES | 268435456 | 磁盘保留 256 MiB 空闲空间 |
| PANORAGATE_SSH_RECORDING_WARNING_PERCENT | 80 | 总量占比预警百分比，范围 1～99 |
| PANORAGATE_SSH_RECORDING_RETENTION_DAYS | 0 | 按会话结束时间计算的保留天数；0 表示无限期 |
| PANORAGATE_SSH_RECORDING_CLEANUP_ENABLED | false | 自动清理开关，启用时必须配置正数保留天数 |

总量限制启用时不得小于单文件限制。目录原有数据超过总量不会被自动删掉，但会阻止新录像写入。定时容量检查默认每 60 秒执行；超过阈值、磁盘不足、路径或目录独占锁异常会记录服务日志，恢复正常也会记录日志。当前提供服务日志预警和容量接口，尚无邮件、短信或外部告警平台联动。

持有 `fortress:ssh:storage` 权限的用户可通过 `GET /fortress/ssh/storage` 查询容量、磁盘空闲、活跃录像、保留配置与当前批次到期数量。该接口不缓存，只持有审计查询权限不足以读取容量信息。

保留天数与清理开关通过受控部署配置修改，重启生效。可先设置正数天数、保持清理关闭，通过容量接口预览候选数量；确认本地保留制度及备份后再启用。每轮最多 100 条，每小时一轮，可通过 panoragate.ssh.recording-cleanup-batch（1～1000）和 recording-cleanup-interval-ms 调整。默认配置不会删除录像。

清理条件是会话已 CLOSED/FAILED 且 ended_at 早于数据库当前时间减去保留天数。先将录像状态改为 EXPIRE_PENDING，再删除文件，最后写为 EXPIRED。文件删除或最终 SQL 更新失败时保留待重试状态；进程中断后再次执行可以继续，不会回退成可下载状态。正在录制及下载流尚未关闭的文件会跳过。到期后命令审计仍可查询，直接请求录像返回 410。该机制不清理 MySQL 会话和命令表；审计表容量运营与数据归档仍是后续工作。

## 离线备份

[备份工具](../deploy/panoragate-backup.py) 需要 Python 3.11+、MySQL 8 的 mysql/mysqldump 客户端和必要的数据库权限。下例适用于备份机可直连 MySQL 的部署，示例路径和库名须换成实际值。Compose 默认不对宿主机开放 MySQL，请参考 [Docker 容器内导出步骤](DOCKER.md#4-手动主密钥轮换)，并另行保存录像和平台文件；单独的 SQL 导出不是下述工具的完整备份包。

准备一个受保护的 MySQL 配置文件：

```ini
[client]
host=127.0.0.1
port=3306
user=panoragate_backup
password=填写该环境的密码
```

凭据只由客户端通过 --defaults-file 读取，不写在命令行或备份包中。Unix 下配置文件必须是 0600；Windows 下由部署方限制 ACL，仅允许服务操作账号及系统管理员访问。备份与恢复目标目录在 Unix 下为 0700，在 Windows 下设置仅当前账号、SYSTEM 和 Administrators 的继承 ACL。备份内容仍包含敏感业务数据与加密凭据，应放在受控备份存储；此工具没有对整个备份包进行加密。

先停止 PanoraGate 及所有其他数据库写入者，再执行。--offline 表示操作者已经完成停写；目录锁能检查录像写入进程，不能证明没有其他数据库写入者。SSH、数据库或桌面有未恢复的 ACTIVE/CONNECTING 会话时，先正常启动并干净停止系统完成重启标记，再备份。恢复旧版备份请使用对应版本工具。

```text
python deploy/panoragate-backup.py backup --offline --defaults-file /secure/mysql-client.cnf --database panoragate --recordings /srv/panoragate/recordings/ssh --desktop-recordings /srv/panoragate/recordings/desktop --data /srv/panoragate/data --output /backup/panoragate-example
python deploy/panoragate-backup.py verify --backup /backup/panoragate-example
```

所有路径由操作者显式提供，输出目录必须不存在且父目录已经存在。工具拒绝源目标嵌套、链接路径及硬链接；数据库先核对平台、资产、SSH 和数据库审计表，再导出指定库的应用表。工具适用于当前 InnoDB 表结构；发现自建视图、触发器、存储过程、事件或非 InnoDB 表时拒绝备份，避免静默遗漏，需单独制定备份方案。录像与平台文件复制前后校验源数据一致性，最后生成文件清单和 SHA-256。导出失败或源文件变化时不生成完成清单，保留部分输出供排查，重试使用新目录。

工具不会备份 Redis 缓存、运行日志、JAR、凭据主密钥、Token 密钥、部署配置或原生入口主机私钥。数据库、主密钥、部署配置、原生主机密钥需分别受控保存，不能因为有 database.sql 就认为可恢复托管凭据。

V030 之后，数据库 dump 已包含 `pg_credential_key_state` 的当前 `kek_id` 与认证校验密文（不包含 KEK 本身）。备份人员需记录对应的非秘密 key ID，并另行加密保存同一把主密钥；手动轮换后的历史数据库备份仍需对应旧主密钥。现有 v2 清单格式不变，旧备份恢复后需要补齐包括 V030 在内的所有缺失迁移，再用原主密钥启动。Docker 离线轮换与数据库导出参见 [DOCKER.md](DOCKER.md)。

## 隔离恢复演练

恢复只接受尚不存在的新数据库和三个新目录（SSH 录像、桌面录像、平台文件），禁止使用备份记录的原数据库名。恢复账号应限定在隔离环境，并有创建指定新库及导入权限。工具不覆盖已有文件，不删除既有数据库；失败时保留部分恢复目标，由操作者核对后处理，再使用新目标重试。

```text
python deploy/panoragate-backup.py restore --offline --defaults-file /secure/restore-client.cnf --database panoragate_restore_example --backup /backup/panoragate-example --recordings /restore/ssh-example --desktop-recordings /restore/desktop-example --data /restore/data-example
```

仅恢复自己保管的可信备份。SHA-256 校验用于发现损坏，不是数字签名；有能力重写备份和清单的人也能重写 SQL。不要导入来历不明的备份。

恢复后另外提供备份对应的同一凭据主密钥及受保护的原生主机密钥，在隔离环境配置数据库、Redis、平台文件和录像路径。验证用户登录、资源授权、一次真实凭据使用、历史命令查询和历史录像回放，再按部署流程切换。Redis 登录态不迁移，用户重新登录。工具单元测试通过不能替代这次真实恢复演练。

本版备份要求已执行 V023，生成 panoragate-offline-v2 清单，包含 MySQL、SSH 录像、桌面录像及平台文件；备份检查两份录像目录锁，并拒绝遗留活跃桌面会话。当前 v2 恢复须包含统一审计表，V023 前的 v2 备份不直接导入新版。恢复旧 v1 后须停写并按[迁移清单](OPERATIONS.md#数据库初始化与追加升级)补齐所有缺失版本，不能只执行到 V023。主密钥与配置仍单独恢复，业务目标数据库不由堡垒机备份工具备份。

桌面目录配置、预留容量、文件格式、录像失败处理及无自动清理的边界见[网页桌面](DESKTOP.md)。上文 SSH 的保留期、容量接口和定时预警仅适用于 SSH；不要把其配置误用于桌面录像。
