# Docker 部署与密钥管理

## 1. 部署范围

当前 Compose 面向 **Linux 根用户模式 Docker Engine（Docker Compose v2）、单节点、独立 MySQL 8.4 与 Redis 7.4**。从源码构建后端 JDK 21 镜像和 Vue/nginx 镜像。宿主机必须支持 POSIX 文件权限、同一文件系统内的原子重命名及跨进程文件锁。不要将数据目录放在不支持这些语义的网络文件系统上。rootless Docker、用户命名空间 UID 重映射和 Docker Desktop 文件共享需另行适配权限与锁；当前不声明已验收。Linux 原生 RDP/VNC、媒体依赖及发行许可边界见 [DESKTOP.md](DESKTOP.md)、[第三方来源与声明](../README.md#第三方来源与声明)。

服务默认仅向宿主机回环地址发布网页端口 8088，MySQL、Redis、后端端口不直接对外发布。生产环境可使用现有 HTTPS 反向代理或下方的内置 HTTPS 叠加配置，并设置 `PANORAGATE_WEB_ORIGINS` 为实际浏览器 Origin（包含协议及非默认端口，不含尾随 `/`）。非敏感部署变量可按需通过宿主机环境或 Compose `.env` 配置，**不要把实际密钥写进 `.env`、Compose 文件、Dockerfile、构建参数、前端或源码**。

| 环境变量 | 默认值 | 用途 |
|---|---|---|
| `PANORAGATE_DEPLOY_ROOT` | `/opt/panoragate` | 宿主机专用持久目录，必须位于源码目录之外 |
| `PANORAGATE_HTTP_BIND` | `127.0.0.1` | 网页端口监听地址 |
| `PANORAGATE_HTTP_PORT` | `8088` | 网页端口 |
| `PANORAGATE_WEB_ORIGINS` | `http://localhost:8088,http://127.0.0.1:8088` | WebSocket/连接票据允许的网页 Origin |
| `PANORAGATE_RDP_ENABLED` / `PANORAGATE_VNC_ENABLED` | `true` | 可在未验收的 Linux 原生环境按需关闭协议 |

构建镜像前如需桌面功能，请先准备匹配的[原生构件](DESKTOP.md#原生构件与验收)。Docker 构建上下文排除 `target/`，仅在本机 Maven 输出目录生成文件不会带入镜像。没有准备好时，在 Compose 环境中将上述两个协议开关设为 `false`。

### 免费版入口和网络

基础部署只启动 `web`、`server`、`mysql`、`redis`。`web` 内的 Nginx 同时负责 Vue、`/prod-api/`、SSH/桌面 WebSocket 及大文件流，后端目标固定为 `server:8080`。`web` 文件系统只读，运行时 PID 和缓存使用临时内存挂载。详见[容器拓扑与扩展边界](ARCHITECTURE.md#免费版容器拓扑)。无需安装第二个 Nginx、OpenResty 或云浏览器，勿将 `deploy/docker/extensions` 中的设计示例用于启动。

| 部署方式 | 对外入口 | Compose 选择 |
|---|---|---|
| 本机体验 / 同机外层反代 | 默认 `127.0.0.1:8088` → `web:80` | 仅 `compose.yml`，沿用原命令 |
| `web` 直接终止 HTTPS | 默认 `127.0.0.1:443` → `web:443` | `compose.yml` + `compose.https.yml`，只发布 HTTPS |

**已有 HTTPS 网关**：保持基础部署，将整站转发到网页端口，而不是直接访问 Spring Boot。保留浏览器 Host（含非默认端口）、Origin、WebSocket Upgrade 与子协议头；不要记录票据头。为大文件路径同步调整外层请求大小、缓冲和超时。外层若不在同一宿主机，需将 `PANORAGATE_HTTP_BIND` 改为受保护的内网地址并限制来源。审计地址边界见[认证与文件边界](ARCHITECTURE.md#认证与文件边界)。

**由容器直接终止 HTTPS**：需 Docker Compose **2.24.4+**，使用 `!override` 替换端口而非追加。准备源码目录外的专用证书目录，只包含 `fullchain.pem` 和 `privkey.pem`，不要挂载整套证书仓库。私钥限制为部署管理员可读，证书域名需与浏览器地址一致。以下是示例 `.env`（替换域名、监听地址和目录；不是给开发环境加载的 `.env.example`）：

```dotenv
COMPOSE_FILE=compose.yml:compose.https.yml
PANORAGATE_TLS_DIR=/etc/panoragate/tls
PANORAGATE_HTTPS_BIND=127.0.0.1
PANORAGATE_HTTPS_PORT=443
PANORAGATE_WEB_ORIGINS=https://gate.example.com
```

按需改为宿主机实际服务 IP；非 443 端口须同时写入 Origin。`docker compose config --quiet` 检查合并，`docker compose config --services` 应只显示四个常驻服务。后续初始化、升级、维护都在同一工程根目录使用同一份 `.env`，或每次都显式传 `-f compose.yml -f compose.https.yml`。HTTPS 模式不发布 HTTP，不提供 HTTP 跳转，不自动申请证书。续期替换证书后用 `docker compose exec web nginx -t && docker compose exec web nginx -s reload` 验证并重载。

## 2. 首次安装（仅新部署）

从源码工程根目录，在 Docker 宿主机上执行：

```sh
sudo sh deploy/docker/init.sh
```

如需自定义部署目录，在后续每个 Compose 命令使用同一个 `PANORAGATE_DEPLOY_ROOT`，并在首次安装时显式传递给 `sudo`，例如 `sudo env PANORAGATE_DEPLOY_ROOT=/srv/panoragate sh deploy/docker/init.sh`。不要在宿主机上为备份或迁移已有数据库执行新的初始化命令。初始化脚本仅创建新的专用宿主目录并执行 `init-secrets` 一次性容器（无网络），使用 Java `SecureRandom` 生成独立密钥和密码，持久化后退出。密钥值不会由安装命令打印。

```text
/opt/panoragate/                   # 宿主机独立目录，0700
├── .panoragate-init.lock          # 初始化互斥锁
├── .panoragate-instance-id        # 防止整个密钥目录丢失后误生成新密钥
├── secrets/                      # 0700，部署管理员管理
│   ├── instance-id               # 非秘密的部署标识
│   ├── credential-key.lock       # 运行/维护互斥锁，永不替换
│   ├── server/                   # UID/GID 10001；仅后端只读挂载
│   │   ├── PANORAGATE_CREDENTIAL_MASTER_KEY
│   │   ├── PANORAGATE_TOKEN_SECRET
│   │   ├── PANORAGATE_DB_PASSWORD
│   │   ├── PANORAGATE_REDIS_PASSWORD
│   │   └── PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD  # 初次安装临时文件
│   ├── mysql/                    # root，仅 MySQL 可读
│   │   ├── app-password
│   │   └── root-password
│   ├── redis/                    # UID/GID 10001，仅 Redis 可读
│   │   ├── password
│   │   └── redis.conf
│   └── archive/                  # 旧主密钥受控归档，不挂载到后端
├── data/
│   ├── mysql/
│   ├── redis/
│   ├── platform/
│   └── logs/
└── recordings/
```

主密钥是 16 个随机字节的 Base64 编码（SM4），Token 签名秘密是独立的 64 个随机字节的 Base64 编码，数据库/Redis/初始管理员密码分别随机生成。现有 `TokenService` 的签名派生方式兼容既有文本密钥，不因为升级而修改已有签名值。除 MySQL 自行管理其数据目录外，初始化创建的密钥与持久化文件目录均使用受限权限（目录 0700、密钥文件 0600）；应用容器以 UID/GID 10001 运行，MySQL root 密码不提供给后台。

初始化是显式、幂等且拒绝覆盖的：已有完整密钥时只检查并保留；密钥缺失、不完整、存在已安装标记但密钥目录丢失、数据目录已有内容或发现未完成的初始化目录时退出失败。不得删除数据或残留初始化目录来绕过检查。Docker 绑定挂载配置 `create_host_path: false`，普通 `docker compose up` 不创建空替代密钥目录。`secrets/server` 以只读方式挂载到 `/run/secrets`，Spring `configtree:` 从同名文件读取配置。容器重建、升级和重启均使用已有文件，不生成新密钥。宿主机 root/Docker 管理员可以读取挂载文件，因此该方案不防御宿主机管理员失陷；需保护宿主机、磁盘、备份及 Docker 生命周期权限。

**启动前将原始主密钥单独安全备份**，不要与数据库 dump 放在同一份备份或同一个访问控制边界内。数据库备份单独保存并进行恢复验证。然后启动：

```sh
docker compose up -d --build --wait --wait-timeout 240
docker compose ps
```

检查四个服务均为 `healthy`。MySQL 与 Redis 就绪后启动 Java，Java 容器本机 `GET /` 成功后启动 Nginx，Nginx 在本机检查网页首页。探测不创建验证码或登录会话，也不代表运维目标、原生桌面组件已经可用。如启动超时，检查 `docker compose ps -a` 和 `docker compose logs --tail=80 server web`，不要重新初始化密钥。通过实际网页入口访问 `/prod-api/getInfo`，未登录时应返回 HTTP 401；如果得到 HTML，检查 API 转发路径。

MySQL 官方镜像只在全新空数据目录首次启动时按文件名执行挂载的 [SQL 脚本](../sql/)。旧库升级不自动执行迁移。MySQL 与 Redis 的健康检查成功后后端启动；后端缺少有效主密钥或 V030 校验不通过会退出。第一次网页登录用户名为 `admin`。初始化密码文件由管理员在宿主机通过受控终端读取（不要粘贴到聊天、日志或屏幕共享中）：

```sh
sudo cat /opt/panoragate/secrets/server/PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD
```

成功登录并将密码保存在组织的密码管理器后，可以移除这一临时文件，并重建后端容器以清除进程中已读取的初始化密码。仅在确认管理员初始化完成后操作。后续启动不重置已初始化的管理员。

## 3. 启动时的数据库主密钥校验

V030 增加 `pg_credential_key_state` 单行元数据表，保存非秘密的 UUID `kek_id` 及由主密钥认证加密的随机校验数据 `key_check`。每个账号原有 DEK 包裹格式 `pg1:` 不改变；使用单一活动主密钥和一次事务的离线轮换，因此无须为每行引入在线 keyring 或重复的 `kek_id` 列。

- 首次启动（V030 未绑定）：必须使用已有数据的原主密钥验证所有托管账号的包裹密钥、密码及参数认证密文，通过后才绑定新 `kek_id`。
- 后续启动：在 Spring 上下文初始化期间认证数据库 `key_check`；错误、缺失或不匹配的主密钥拒绝启动，不回退到明文或其他密钥。
- 单个账号密文可能独立损坏；实际凭据使用与离线轮换继续校验其数据完整性。
- Docker 后端在生命周期内持有 `credential-key.lock` 的共享锁，轮换容器需获取独占锁。锁文件是稳定对象，禁止删除、替换或通过不同部署根目录绕过。

**从旧版单网络 Compose 升级**：保留原项目名、部署根目录和密钥。备份后在维护窗口更新 Compose 并执行 `docker compose up -d --build --wait --wait-timeout 240`，网络变化会重建相关容器、断开在线会话。若有独立脚本依赖原 `default` 网络，请改为受控维护入口；不要为了兼容把数据库端口发布到公网。此次网络改造本身没有新增 SQL。

已有部署按[数据库升级清单](OPERATIONS.md#数据库初始化与追加升级)停写、备份并补齐缺失迁移，使用原来的主密钥启动，重新登录刷新菜单。**不可用新主密钥替换旧主密钥试图重新初始化**。RDP 交换盘使用容器内独立的 1 GiB tmpfs，见[桌面交换](DESKTOP.md#剪贴板与文件传输)。

## 4. 手动主密钥轮换

没有自动轮换任务、在线多密钥管理或 Web UI 密钥接口。维护命令必须停掉所有访问该数据库的 PanoraGate 后端（包括非 Compose 运行的实例），数据库容器保持运行。Docker 共享/独占文件锁会阻止正常 Compose 后端在线时执行维护。

1. 在计划停机窗口停止后端：

   ```sh
   docker compose stop server
   ```

2. 独立备份数据库、当前主密钥、部署凭据及相关录像，验证备份可恢复。可按 [STORAGE.md](STORAGE.md) 使用离线备份工具。Docker 数据库未对外发布，使用受控的容器内 MySQL 客户端导出到独立的受保护备份位置即可（密码通过容器内文件读取，不在命令行参数中传值）。数据库 dump 与旧主密钥必须可按 `kek_id` 配对恢复；将该 ID 记录到备份清单。`SELECT kek_id FROM pg_credential_key_state WHERE singleton_id=1` 可用于查询非秘密的当前 ID。

   示例（在权限受控的宿主机终端操作；`/secure/db-backup` 代表独立受保护的备份介质，需预先准备，禁止覆盖已有备份）：

   ```sh
   umask 077
   set -C
   docker compose exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/app-password)" exec mysql --protocol=TCP -h 127.0.0.1 -u panoragate -D panoragate -Nse "SELECT kek_id FROM pg_credential_key_state WHERE singleton_id=1"'
   docker compose exec -T mysql sh -c 'MYSQL_PWD="$(cat /run/secrets/root-password)" exec mysqldump -u root --single-transaction --quick --hex-blob --no-tablespaces --set-gtid-purged=OFF --skip-add-locks --skip-add-drop-table --skip-triggers panoragate' > /secure/db-backup/panoragate-before-rotation.sql
   ```

   检查导出命令的退出状态及备份非空，完成隔离恢复验证；主密钥文件应另行复制到独立加密备份介质，不与上面的 dump 同存。该示例只备份数据库，录像/平台文件等仍须另行备份。

3. 确认已完成并验证上述独立备份后执行：

   ```sh
   docker compose --profile maintenance run --rm --no-deps \
     -e PANORAGATE_ROTATION_BACKUP_CONFIRMED=true rotate-credential-key
   ```

   该确认参数仅表示操作者已验证备份，不会自动创建数据库备份或保证备份有效。维护容器不会启动 Spring 应用，也不会启动 Web/SSH 服务。它在受保护的 `secrets/rotation.pending` 保留新旧密钥和 ID，先将旧主密钥写入 `secrets/archive/<old-kek-id>.key`，在**一个 MySQL 事务**内完成所有 DEK 的解包/新主密钥重包、认证检查及 `kek_id`/`key_check` 更新。`password` 与 `param_json` 密文不会改变。数据库成功提交后才原子切换活动主密钥文件并清除待处理日志。

4. 将归档旧主密钥和对应旧数据库备份分别保存在受控位置，核对当前 `kek_id`，再用新的主密钥进行一次独立备份。重新创建后端：

   ```sh
   docker compose up -d --force-recreate server
   ```

   检查登录、至少一个已有托管账号的真实连接以及审计/录像功能。重新包裹后凭据快照标识改变，仍绑定旧快照的未完成登录审批可能需要重新申请。历史数据库备份需要与其 `kek_id` 对应的旧主密钥；不要提前销毁仍需恢复的历史密钥。若是因主密钥泄漏而轮换，重新包裹 DEK 不能撤销已泄漏的旧 ciphertext/DEK，应评估并在受影响目标系统轮换实际账号凭据。

### 失败与中断恢复

- 如果校验凭据失败或数据库事务回滚，数据库仍使用原主密钥；不要手动覆盖活动文件，不要删除 `rotation.pending`，保持后端停止。
- 如果在数据库提交之后、活动文件切换之前中断，V030 校验会拒绝使用旧文件启动。保护新旧密钥以及日志目录，排除存储或数据库故障后再次运行同一轮换命令，它会按数据库 `kek_id` 验证并完成文件切换，不会重复重包已经提交的账号。
- 如果存在 `rotation.completed`，说明数据库及文件切换已经完成；重新执行维护命令可清理该阶段遗留文件。`rotation.pending`、`.rotation-stage-*`、`.secrets-init-*` 不属于可随意删除的临时文件，异常情况下请先独立备份并由管理员核对状态；不要重新初始化。
- 不要使用不同部署目录挂载同一个数据库运行维护，也不要执行任何在线文件覆盖或独自更换主密钥。

## 5. 手动 Token 签名密钥轮换

```sh
docker compose stop server
docker compose --profile maintenance run --rm --no-deps rotate-token-secret
docker compose up -d --force-recreate server
```

独立维护命令只原子替换 Token 密钥，不更改凭据主密钥及数据库中的托管账号。前一签名密钥签发的 JWT 将无法使用；用户重新登录，原 Redis 登录态随 TTL 到期，停止后端已终止现存会话。无需清空共享 Redis 实例。MySQL/Redis 连接密码不由这两个轮换命令修改，如需变更，必须以独立停机流程同时更新相应服务和后端文件。

## 6. 备份恢复与本机迁移

数据库/录像/平台文件备份与 `secrets/` 必须分开受控保管，尤其是凭据主密钥。仅备份数据库不能还原托管凭据。

- 恢复已有部署：先准备独立的恢复目标，恢复对应数据库备份及同一把主密钥，恢复其所需的部署配置和稳定锁文件/目录权属。不要对已经恢复的数据运行首次初始化。补齐 V030 等尚未执行的迁移后启动，验证数据库与密钥匹配。Redis 登录态可以不恢复，用户重新登录。
- 若迁移到全新的 Docker 目录，在尚未导入旧数据库、启动后端或产生任何托管账号时可以先创建空部署的目录结构与 DB/Redis 连接配置。导入旧库前，用安全文件复制方式保留旧库的**原始主密钥**到新部署的对应密钥文件（保持 UID/GID 10001、0600），不要使用初次生成的另一把主密钥。旧库中 V030 的 ID 和认证数据必须原样保留，若尚未有 V030 则先执行迁移。具体数据库恢复仍须按 [STORAGE.md](STORAGE.md) 在隔离空目标演练，不允许覆盖正在使用的数据库。新 Token 密钥可保留以使用户重新登录。
- 管理员密码初始化值仅用于首个尚未设置密码的 `admin`，恢复的数据库如果已设置密码，不会被它覆盖。

密钥初始化、文件锁和轮换可用[隔离测试脚本](DEVELOPMENT.md#自动化检查)验证。脚本使用的缓存镜像不代表默认 Compose 版本；正式部署仍需完成镜像构建、目标连接与隔离恢复验收。
