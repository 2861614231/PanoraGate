# PanoraGate · 全景御维

面向资产运维、特权访问控制与操作审计的堡垒机。通过浏览器连接服务器、数据库和远程桌面，统一管理访问权限、审批与操作记录。

**免费版公开当前版本源码，仅供非商业使用。企业内部实际运维、客户交付和收费服务等商业用途需要另行取得商业授权。**

[免费版预览][preview-free] · [付费版预览][preview-paid] · [版本对比](#版本对比) · [本地启动](#本地启动)

## 版本对比

| 功能 | 免费版（非商用） | 商业版（付费） |
|---|---|---|
| 商业使用 | 不允许，企业内部实际运维也不例外 | 按商业授权约定使用 |
| 资产与权限 | 资产、IP、入口、角色、资源授权，支持凭据托管和代连 | 包含 |
| SSH 运维 | 网页终端 | 包含 |
| 数据库运维 | MySQL、PostgreSQL、Redis（单机）网页控制台 | 含网页控制台；原生数据库客户端代理按交付范围提供 |
| 远程桌面 | RDP、VNC 网页桌面 | 包含 |
| 访问策略与审批 | 登录时段、命令黑白名单、登录审批、敏感命令审批 | 包含 |
| 审计与回放 | 会话与命令审计；支持 SSH 和桌面录像回放 | 含基础审计；集中报表、告警联动按交付范围提供 |
| Web 应用访问 | 不含 | 云浏览器、应用代理与凭据代填 |
| 目标账号改密 | 不含；保留密码强度策略 | 远程改密、定时批量改密与改密脚本库 |
| 定制交付 | 不含 | 按项目提供协议、应用适配与部署支持 |

商业版包含免费版基础功能。表中的商业扩展是版本范围，不代表全部已开放；具体以演示和交付清单为准。详见[功能与版本计划](docs/FEATURES.md)。

## 产品预览

### 免费版预览

在线演示地址暂未公布。下面是使用示例数据的「我的资产」界面，也可以查看[更多界面截图](docs/UI-STYLE.md#预览)。

![免费版「我的资产」：SSH、数据库、RDP 与 VNC 连接入口](docs/images/ui-workbench.png)

### 付费版预览

在线演示地址暂未公布。可先看[商业扩展功能](docs/FEATURES.md#商业扩展)，了解原生数据库客户端接入、云浏览器和批量改密等场景。

## 当前版本与限制

当前版本为 **0.1.0-SNAPSHOT**。采用 RuoYi 单体后台、Spring Boot **4.1.2**、JDK **21**、Vue 3；后端按 Maven 模块组织，最终打包为一个服务。

- **SSH**：「我的资产」只提供网页连接，不提供原生 SSH 客户端入口。当前目标 SSH 连接跳过主机指纹校验，登记指纹不会影响连接准入；请在隔离环境中体验。见 [SSH 操作说明](docs/SSH.md)。
- **数据库**：MySQL、PostgreSQL、Redis 单机网页运维带登录审批、入口策略、持续授权和审计。协议能力及兼容性见[数据库网页运维](docs/DATABASE.md)。
- **远程桌面**：RDP 使用 FreeRDP JNI，VNC 使用 Java RFB。支持凭据代连、登录审批、键鼠和回放；不提供剪贴板、文本注入或文件交换。真实目标与生产部署仍需验收，见[桌面运维](docs/DESKTOP.md)。
- **密码管理**：免费版不提供目标账号改密或平台账号密码修改与重置。创建用户可设置初始密码；更新托管凭据只修改 PanoraGate 内保存的值，不修改远端密码。
- **存储**：使用 MySQL、Redis 和本地持久化目录，不要求 ClickHouse 或 MinIO。已提供磁盘容量保护、默认关闭的到期录像清理和离线备份恢复工具；真实 MySQL 恢复演练待做，旧 ClickHouse 审计与录像未导入。详见[存储与备份](docs/STORAGE.md)。

## 当前包含

根 POM 直接聚合启动与平台模块。[panoragate-fortress](panoragate-fortress/pom.xml) 聚合堡垒机业务和支撑模块，[panoragate-protocol](panoragate-fortress/panoragate-protocol/pom.xml) 在其下聚合 SSH、数据库、RDP 和 VNC 实现。

| 模块 | 职责 |
|---|---|
| panoragate-server | 唯一启动入口、平台 Controller、首次管理员初始化 |
| panoragate-framework | Spring Security、Token、数据源、平台基础配置 |
| panoragate-system | 若依用户、角色、菜单、组织、字典、参数与日志服务 |
| panoragate-common | 平台基础类型与公共工具 |
| [panoragate-core](panoragate-fortress/panoragate-core/) | 独立资产、入口、IP、账号加密、堡垒机角色与资源授权、单次凭据执行上下文 |
| [panoragate-domain](panoragate-fortress/panoragate-domain/) | 已迁入的堡垒机实体、DTO、枚举及资产 DTO |
| [panoragate-spi](panoragate-fortress/panoragate-spi/) | 已迁入的授权、审计、审批、录像及运行时契约 |
| [panoragate-protocol-ssh](panoragate-fortress/panoragate-protocol/panoragate-protocol-ssh/) | Apache MINA SSHD 2.20.1、VT 回显确认、SSH PTY 与命令审计 |
| [panoragate-protocol-database](panoragate-fortress/panoragate-protocol/panoragate-protocol-database/) | MySQL / PostgreSQL JDBC 与受限 RESP2 Redis 单机网页连接器 |
| [panoragate-protocol-rdp](panoragate-fortress/panoragate-protocol/panoragate-protocol-rdp/) | FreeRDP JNI、桌面帧与键鼠协议运行时 |
| [panoragate-protocol-vnc](panoragate-fortress/panoragate-protocol/panoragate-protocol-vnc/) | Java RFB、VNC 密码认证与桌面会话运行时 |
| [panoragate-media](panoragate-fortress/panoragate-media/) | 会话独立 H.264 / WebRTC 媒体 JVM 与 MP4 录像 |
| [panoragate-native-audit](panoragate-fortress/panoragate-native-audit/) | RDP / VNC 原生审计记录与录像编码 |
| [panoragate-net](panoragate-fortress/panoragate-net/) | 已迁入的 PROXY protocol v1/v2 工具 |
| panoragate-ui | Vue 3 管理界面与品牌首页 |

平台代码暂保留 `com.ruoyi` 包名，堡垒机代码使用 `com.panoragate`。不依赖 Nacos、Sentinel、Feign 或独立网关。业务模块通过本地接口调用。

## Docker 部署（推荐）

在 Linux Docker Compose 宿主机的源码目录执行首次初始化（默认使用宿主机 `/opt/panoragate`，需要部署管理员权限）：

```sh
sudo sh deploy/docker/init.sh
```

初始化只生成一次独立密钥和初始管理员密码。完成独立主密钥备份后再启动：

```sh
docker compose up -d --build
```

默认网页为 `http://127.0.0.1:8088`，数据库、Redis 和后端端口不向宿主机发布。密钥保存在部署目录 `secrets/`，后端只读挂载，不进入镜像、环境变量或数据库。生产访问需配置 HTTPS 和实际允许的网页 Origin。已有库恢复或迁移、密钥丢失及手动轮换请参阅 [Docker 部署与密钥管理](docs/DOCKER.md)；**不得对已有数据直接生成新主密钥**。Linux 容器及真实协议运行仍需目标环境验收。

## 本地启动

源码中的 `application.yml` 与 `application-druid.yml` 仅包含公开默认值，从外部配置读取敏感参数。本机开发可从项目根目录使用被 Git 和 Docker 构建排除的 `config/application.yml`、`config/application-druid.yml`，或通过受保护的进程环境注入密钥。请勿将本机密钥复制回 `src/main/resources`。

准备 JDK 21、Maven 3.9、Node.js 22 或更高版本，以及独立的 MySQL 8 数据库和 Redis 实例。构建验收使用 Node.js 24。

1. 新建空数据库 `panoragate`，字符集 `utf8mb4`，为其建立独立数据库账号。使用 MySQL 客户端（`--default-character-set=utf8mb4`）按文件名顺序导入 `sql/V001__platform.sql` 至 `sql/V031__schema_comments.sql`，各执行一次。已有环境先备份，在停写窗口按顺序补齐迁移；V031 仅补齐表和字段注释。V023 删除旧协议事件表，不迁移旧审计事件，不删除会话或录像。应用不会自动执行 SQL；MySQL DDL 失败后先核对已完成的语句。升级登录审批参见 [登录审批](docs/LOGIN-APPROVALS.md)。
2. 按 `.env.example` 设置进程环境变量。Spring 不会自动加载该示例文件。至少设置 `PANORAGATE_DB_PASSWORD`、`PANORAGATE_TOKEN_SECRET`、`PANORAGATE_CREDENTIAL_MASTER_KEY`；首次启动另设 `PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD`。
3. 新部署建议生成 64 个随机字节并 Base64 编码作为 `PANORAGATE_TOKEN_SECRET`；已有签名密钥仍兼容。首次管理员密码至少 12 个字符，UTF-8 编码最多 72 字节。初始管理员账号为 `admin`，没有内置通用密码；首次成功设置后可移除初始化密码环境变量，后续启动不会重置已有密码。
4. 从工程根目录执行：

```powershell
mvn verify
java -jar panoragate-server/target/panoragate-server.jar
```

服务默认监听 `8080`。开发前端在另一终端执行：

```powershell
cd panoragate-ui
npm ci
npm run dev
```

开发页面为 `http://127.0.0.1:5173`，`/dev-api` 自动代理到后端 `8080`。若修改后端端口，也需调整 `panoragate-ui/vite.config.js` 的代理地址。登录后可访问 `/panoragate/info` 核对产品信息；该接口需要有效 Token。

生产前端使用 `npm run build:prod`，产物为 `panoragate-ui/dist`。`deploy/nginx.conf.example` 演示如何把 `/prod-api/` 转发到后端；部署时填写实际静态文件目录并配置站点 HTTPS。JAR 和前端产物可从源码重新构建。

首次配置凭据主密钥时，可在 PowerShell 7 执行下述命令生成 16 个随机字节的 Base64 编码；将生成的环境值持久化到受保护的部署配置并单独备份。**这条命令只用于首次生成，不能放进每次启动脚本。**

```powershell
$env:PANORAGATE_CREDENTIAL_MASTER_KEY = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(16))
```

账号密码与参数采用 SM4-GCM 认证加密，每个账号使用独立数据密钥，数据密钥由主密钥包裹。主密钥缺失、格式不符或与 V030 数据库密钥校验记录不匹配时服务启动失败；单个凭据密文损坏时拒绝使用，不回退到旧密钥、明文或密文本身。Docker 提供离线手动主密钥与 Token 密钥轮换，旧版固定密钥或明文转换不支持。详见 [Docker 部署与密钥管理](docs/DOCKER.md)。

SSH 首次使用时，在“资产管理 / 编辑 / 主机信息”添加 SSH 协议，在“账号配置 / SSH”添加密码账号，然后分配资源授权。完成后可从“我的资产 / 查看可用账号”建立网页连接。规则组在角色管理中绑定。目标密码只在服务端用于 SSH 认证。生产环境设置 `PANORAGATE_WEB_ORIGINS` 为实际网页 Origin，录像存放于 `PANORAGATE_SSH_RECORDING_PATH`，默认 `./recordings/ssh`，必须在平台文件目录和 nginx 静态根目录之外。详见 [SSH 操作说明](docs/SSH.md)。

## 继续开发

- [Docker 部署与密钥管理](docs/DOCKER.md)
- [架构与进程边界](docs/ARCHITECTURE.md)
- [免费版与商业版功能计划](docs/FEATURES.md)
- [已迁入范围及下一步迁移顺序](docs/MIGRATION.md)
- [构建验收记录与限制](docs/VALIDATION.md)
- [资产授权、升级与凭据备份说明](docs/OPERATIONS.md)
- [规则选项与命令模板字典维护](docs/RULE-DICTIONARIES.md)
- [资产系统类型字典维护](docs/ASSET-DICTIONARIES.md)
- [堡垒机菜单分组与旧链接兼容](docs/MENUS.md)
- [RDP/VNC、媒体进程与录像](docs/DESKTOP.md)
- [录像容量、保留策略与离线备份恢复](docs/STORAGE.md)
- [上游来源与许可说明](docs/UPSTREAM.md)

## 使用与许可

免费版仅供非商业使用。商业授权针对 PanoraGate 自研部分，不改变任何第三方组件已有的许可。

根目录与前端的 [LICENSE](LICENSE) 和[前端 LICENSE](panoragate-ui/LICENSE) 保留 RuoYi 的 MIT 许可。PanoraGate 自研部分的正式发布条款需在公开分发前确认。本说明不替代许可证；发布源码、JAR 或 Docker 镜像前请核对随包组件的许可和再分发材料，见[上游来源与许可说明](docs/UPSTREAM.md)。

<!-- 在线演示就绪后，将以下链接目标替换为对应的 HTTPS 地址，并更新预览说明。 -->
[preview-free]: #免费版预览
[preview-paid]: #付费版预览
