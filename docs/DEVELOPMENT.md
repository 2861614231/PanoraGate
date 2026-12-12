# 本地开发与验收

本页用于从源码启动单节点测试环境。只想部署服务请看 [Docker 部署](DOCKER.md)。不要把开发实例指向生产数据库、Redis、运维目标或录像目录。

## 准备环境

- 后端：JDK 21、Maven。使用 `mvn -v` 确认 Maven 使用的 Java 版本。模块和入口见[架构说明](ARCHITECTURE.md)。
- 前端：Node.js 20.19+ 或 22.12+ 与 npm。使用仓库的 `package-lock.json`，不要为启动开发环境重建锁文件。
- 数据：独立的 MySQL 和 Redis；可参照 [Compose](../compose.yml) 使用 MySQL 8.4、Redis 7.4。自建空库先按[数据库初始化](OPERATIONS.md#数据库初始化与追加升级)导入全部脚本。已有库不能重新初始化。
- 桌面：RDP 和 VNC 默认启用，但源码不附完整动态库。若只开发平台、SSH 或数据库，先将 `PANORAGATE_RDP_ENABLED` 和 `PANORAGATE_VNC_ENABLED` 设为 `false`；桌面开发另见[原生构件与验收](DESKTOP.md#原生构件与验收)。

## 配置后端

下列变量供**直接启动 JAR** 使用。参考 [.env.example](../.env.example)、[应用配置](../panoragate-server/src/main/resources/application.yml)与[数据源配置](../panoragate-server/src/main/resources/application-druid.yml)。将变量注入后端进程或 IDE 运行配置，`java -jar` 不会自动读取 `.env.example`。从仓库根目录启动时，还需检查本机 `config/` 中是否已有外置 Spring 配置。不要提交真实凭据或把它们放在前端变量里。

| 配置 | 要求 |
|---|---|
| `PANORAGATE_DB_URL`、`PANORAGATE_DB_USER`、`PANORAGATE_DB_PASSWORD` | 指向已初始化的平台库，不是待运维的目标数据库 |
| `PANORAGATE_REDIS_HOST`、`PANORAGATE_REDIS_PORT`、`PANORAGATE_REDIS_DATABASE`、`PANORAGATE_REDIS_PASSWORD` | 默认连接本机 6379、逻辑库 0；测试使用隔离实例或专用逻辑库 |
| `PANORAGATE_TOKEN_SECRET` | 独立生成的随机签名密钥，至少 32 个 UTF-8 字节 |
| `PANORAGATE_CREDENTIAL_MASTER_KEY` | 16 个密码学随机字节的 Base64 编码。新库生成一次并独立备份；重启、重建和升级沿用对应主密钥 |
| `PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD` | 仅首次初始化 `admin` 时设置，至少 12 个字符且最多 72 个 UTF-8 字节。没有通用默认密码；修改此变量不会重置已有密码 |
| `PANORAGATE_STORAGE_PATH`、`PANORAGATE_SSH_RECORDING_PATH`、`PANORAGATE_DESKTOP_RECORDING_PATH` | 默认 `./data`、`./recordings/ssh`、`./recordings/desktop`。分别使用可写的独立目录，录像不得放入平台文件目录或 Web 根目录 |
| `PANORAGATE_WEB_ORIGINS` | 逗号分隔的网页 Origin，包括协议、主机及非默认端口，不含路径。默认允许本机 5173 和 8088 |

## 启动与检查

从仓库根目录构建并启动后端。下面的 `-DskipTests` 只用于快速打包，不代表通过测试。

```powershell
mvn -pl panoragate-server -am -DskipTests package
java -jar panoragate-server/target/panoragate-server.jar --server.address=127.0.0.1
```

默认端口 `8080`。访问 `http://127.0.0.1:8080/captchaImage` 检查验证码接口。若切换 `PANORAGATE_PORT`，同步修改 [Vite 代理目标](../panoragate-ui/vite.config.js)。

Windows PowerShell 7 用户如果**已经有**本机 Windows 用户通过 DPAPI 保护的 `.local/local-secrets.clixml`，可在打包后用 `./deploy/start-local.ps1` 代替 `java -jar`。可选 `-JavaHome` 指定 JDK，`-Background` 后台启动，日志在 `.local/runtime/`。新克隆没有此文件，脚本不会生成它，也不能用其他机器的密文替代。

在另一终端从仓库根目录启动前端：

```powershell
cd panoragate-ui
npm ci
npm run dev
```

打开 `http://127.0.0.1:5173`，用初始化的 `admin` 登录。按[首次配置](OPERATIONS.md#首次配置与使用)分配菜单和目标授权。页面能登录但连接失败时，依次核对浏览器 Origin、WebSocket 代理、授权及审批、目标可达性、录像目录权限和原生库。前端构建与测试见 [UI README](../panoragate-ui/README.md)。

## 自动化检查

除前端命令外，在仓库根目录执行。按改动范围选择；下面列的是检查入口，不是当前提交的通过记录。

| 检查 | 命令与说明 |
|---|---|
| 后端及依赖模块 | `mvn -pl panoragate-server -am test`。包名升级后先清理旧构建产物，再生成原生资源，见[包名升级](OPERATIONS.md#java-包名升级) |
| 原生桌面 | 构件齐全后执行 `mvn -pl panoragate-server -am '-Dfortress.audit.test-native=true' verify`，并对最终 JAR 做[离线自检](DESKTOP.md#原生构件与验收) |
| 前端 | 在 `panoragate-ui/` 执行[单元测试与生产构建](../panoragate-ui/README.md#检查与构建)。浏览器脚本另需 Playwright 和浏览器 |
| 备份工具 | Python 3.11+：`python -B deploy/tests/test_backup.py`。临时目录与模拟 MySQL 客户端，不连接真实数据库 |
| Compose 配置 | `python3 deploy/tests/docker_layout.py`，通过 Compose 2.24.4+ 检查基础、HTTPS、维护和扩展示例的合并结果；不启动服务 |
| 网页入口 | `python3 deploy/tests/docker_layout.py --docker`；需 Linux 本地 Docker、OpenSSL 和缓存的 `nginx:stable-alpine`。随机回环端口、临时证书和模拟上游，检查 HTTP/HTTPS、SPA、API、升级请求头和文件路由，不代表真实协议连接 |
| 四容器联调 | 独立 Linux 测试机先构建 `panoragate-server/target/panoragate-server.jar` 和 `panoragate-ui/dist`，缓存 `nginx:stable-alpine`、`eclipse-temurin:21-jre-jammy`、`mysql:8.4`、`redis:7.4-bookworm` 后执行 `sudo python3 deploy/tests/docker_layout.py --stack`。临时项目使用合成密钥和全新数据库，挂载本地构建产物并禁用原生桌面，不代替发行镜像构建或目标资产联调 |
| 密钥与轮换 | 仅在独立 Linux 测试主机、完成 JAR 构建且具备 JDK 21、Python 3、Docker Compose 和缓存镜像 `mysql:8.0`、`redis:7.0`后，审阅并执行 `sudo python3 deploy/tests/docker_key_smoke.py --docker`。该脚本需要 root，使用临时项目，不应用于现有部署 |

### 历史验证边界

- 2026-12-12：WSL Ubuntu 22.04、Docker Engine 29.1.3、Compose 2.40.3 上完成 `docker_layout.py --docker`、`--stack` 和 `docker_key_smoke.py --docker`。四容器测试使用 MySQL 8.4 / Redis 7.4、JAR 与 Vue 本地产物，验证空库、首页、API 与未授权响应；密钥轮换测试使用缓存的 MySQL 8.0 / Redis 7.0。未验证发行镜像全量源码构建及真实目标连接。
- 2026-12-10 的密钥回归使用 MySQL 8.0、Redis 7.0 和当时的迁移集，不代表默认 Compose 镜像或后续脚本已完成安装验证。当时完整 `ApplicationAssemblyTest` 仍有 7 项提示符等待或共享数据相关失败；以重新执行的结果为准。
- [2026-11-12 的 npm 审计快照](npm-audit-2026-11-12.json)仅对应当时的依赖树。发布前按当前锁文件复查依赖，不能把历史告警数当成当前结论。
- H2、协议替身、模拟接口及离线媒体样本只能验证局部行为。验收时记录代码版本、SQL 版本、环境、实际执行命令、结果和未覆盖项，避免保存令牌、密码或业务数据。

## 部署验收清单

在隔离环境使用专用测试账号和目标，对启用的功能逐项检查：

- [ ] **安装与升级**：分别验证空库和已有库路径，确认主密钥匹配、用户可重新登录、菜单授权正确，未重复执行迁移。
- [ ] **授权与审批**：未授权用户不能连接；已授权用户按规则申请，验证单次使用、时段复用、过期和撤权。分别测试查看本人记录、查看全部、关闭他人会话。
- [ ] **SSH 与 SFTP**：验证主机指纹、命令管控、终端回放、文件操作和取消、路径限制、文件审计；独立文件会话不启动 Shell。
- [ ] **数据库**：按目标版本验证认证、TLS、只读查询、结果截断、取消和事件回放。未确认执行结果时先核实目标状态，不自动重试写入。
- [ ] **桌面**：真实 RDP 与 VNC 验证图形、键鼠、断开和重连，检查剪贴板方向、RDP 交换盘清理、VNC 独立 SFTP 授权、录像封存和回放。
- [ ] **恢复**：在新库与新目录完成[隔离恢复演练](STORAGE.md#隔离恢复演练)，用对应主密钥验证托管代连、历史审计和两类录像。仅校验备份清单不算完成恢复。
