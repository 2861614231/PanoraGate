# PanoraGate 社区版 · 安装说明

这是本地预发行包。先看 `VERSION` 和 `release.json`：`offline` 含四个镜像，`online` 需要仓库已提供对应标签。没有上传镜像时请选择 **offline**。请只使用可信来源的发行包，SHA-256 校验检测传输损坏，不证明发布者身份。

## 第一次安装

在同架构的 Linux 测试机使用本地 rootful Docker Engine、Docker Compose 2.24.4+、Bash、Python 3.10+、GNU tar。无需安装 Java、Node、数据库客户端或下载源码。请预留至少 5 GiB 空闲空间，另为数据库、录像和备份留空间。请使用 Linux 本地文件系统；WSL 下请在 `/opt` 或 `/var/tmp` 安装，不要把密钥目录设置到 `/mnt/c` 或 `/mnt/e`。必须先解压，不要在源码目录运行。

```bash
bash verify.sh
sudo bash install.sh
```

默认监听 `http://127.0.0.1:8088`，仅这台机器可访问。脚本会先导入镜像，在 `/opt/panoragate` 创建独立密钥。按提示另行安全备份 `secrets/server/PANORAGATE_CREDENTIAL_MASTER_KEY` 后再确认启动。`--init-only` 只初始化，`--yes` 跳过确认，仅适合自动化隔离测试。安装中断后如已有 `community.json` 请用 `start.sh`，不要重新初始化已有数据。

管理员用户名 `admin`。通过宿主机受保护的终端读取 `/opt/panoragate/secrets/server/PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD`，不要发送到聊天、工单或日志。首次登录后更改并安全保存密码。部署目录与主密钥丢失不能靠重新安装恢复。

可选：用专用证书目录（仅 `fullchain.pem`、`privkey.pem`，私钥权限 0600）部署 HTTPS。替换示例 IP 和域名，生产场景需先核对访问控制与许可证。以下为另一种**首次安装**方式，不要对同一目录执行两次：

```bash
sudo bash install.sh --root /srv/pg --project pg-demo --bind 192.0.2.10 --port 443 \
  --origin https://gate.example.com --tls-dir /etc/pg-tls
```

`--origin` 是浏览器打开的完整来源，非默认端口也要写入，不带尾部斜杠。使用外层反代时保留真实 Origin、Host、WebSocket 升级和子协议头。反向代理须允许长连接及大文件流。没有配置 HTTPS 时不要直接暴露到公网。

## 运维

解压目录或安装后的 `部署目录/releases/版本号/` 可运行以下命令。自定义目录时每条命令需加 `--root /srv/pg`。安装目录的 `community.json` 保存非敏感实例配置，不能自行删除。保留离线包以便镜像被清理后重新导入。不要用裸 `docker compose up` 代替脚本。

```bash
sudo bash status.sh
sudo bash restart.sh
sudo bash stop.sh
sudo bash start.sh
```

网页入口、Java 后端、MySQL 和 Redis 均应为 `healthy`。新库按序执行 `sql/`。`release.json` 的 `desktop` 指示是否包含桌面运行时，实际目标连接与策略需另行验证。SFTP、RDP 交换盘和剪贴板需按账号授权。

## 停机备份与升级

先停掉所有写入方，选择受控、独立、尚不存在的备份目录。备份会临时启动该实例的 MySQL，结束后不自动启动系统。备份包括数据库、平台数据、SSH 与桌面录像；**不包括密钥、部署配置、证书、Redis 及临时交换盘**。另行安全备份匹配的主密钥和实例配置，并在独立环境验证恢复。

```bash
sudo bash stop.sh
sudo bash backup.sh --output /srv/pg-backups/before-update
sudo python3 deploy/panoragate-backup.py verify --backup /srv/pg-backups/before-update
sudo bash start.sh
```

只支持此发行体系安装的实例升级。从**新版解压目录**运行，脚本会先检查版本、架构、组件、迁移清单，再停机备份、切换并等待健康。`--key-backed-up` 必须在确认已独立保存原主密钥之后才可使用。SQL 有变化、降级、同版本、已有源码部署一律拒绝。失败时保留备份和旧版本目录，检查状态后人工恢复；不会强制回滚数据库。

```bash
sudo bash upgrade.sh --backup /srv/pg-backups/update-002 --key-backed-up
```

更多说明见 `docs/`。保留 `LICENSE`、`LICENSES/` 及第三方声明；仅供本地验收，向他人分发前须核实所有实际包含的组件及对应源码等许可要求。
