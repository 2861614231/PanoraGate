<p align="center">
  <img src="panoragate-ui/src/assets/logo/panoragate.svg" alt="PanoraGate 标志" width="64" height="64">
</p>

<h1 align="center">PanoraGate · 全景御维</h1>

<p align="center"><strong>面向服务器、数据库和远程桌面的网页堡垒机</strong></p>

<p align="center">
  <a href="#核心功能">核心功能</a> · <a href="#产品预览">产品预览</a> · <a href="#docker-部署">Docker 部署</a> · <a href="#版本对比">版本对比</a> · <a href="#文档导航">文档导航</a>
</p>

运维人员从「我的资产」或「运维终端」打开已授权的连接，无需为每种协议单独安装客户端。管理员可以统一管理资产和托管账号，设置哪些人、在什么时段、用哪个账号访问目标，并在事后查询会话和操作记录。

## 核心功能

- **资产与凭据**：集中管理资产、IP、协议入口和托管账号，按角色授权到具体入口、IP 和账号。托管凭据加密保存，由平台代连。
- **SSH 网页终端**：从浏览器登录服务器并执行命令，支持命令审计、终端录像回放和单独授权的 Web SFTP。见 [SSH 运维](docs/SSH.md)。
- **数据库网页控制台**：通过浏览器操作 MySQL、PostgreSQL 和单机 Redis，查看查询或命令结果。见[数据库运维](docs/DATABASE.md)。
- **RDP / VNC 网页桌面**：在浏览器里使用键盘和鼠标操作远程桌面，支持桌面会话审计与录像回放。见[桌面运维](docs/DESKTOP.md)。
- **访问策略与审批**：设置允许登录的日期和时段，按角色与目标配置单次或时段登录审批；SSH 和数据库可配置命令黑白名单与敏感命令审批。
- **审计与回放**：统一查询各协议的会话与操作记录，回放 SSH 终端、数据库命令与结果、远程桌面录像。

## 产品预览

以下为免费版使用示例数据的界面截图；在线演示地址暂未公布。

### 我的资产

从统一入口查看授权资产和可用账号，发起 SSH、数据库、RDP 或 VNC 连接。

![我的资产：左侧主机分组和 SSH、数据库、RDP、VNC 连接卡片](docs/images/ui-workbench.png)

<details>
<summary>查看登录审批与会话审计</summary>

**登录审批**：按协议查看申请和处理状态。

![登录审批：我发起的申请及状态、协议筛选](docs/images/ui-unified-approvals.png)

**会话审计**：按协议筛选运维会话，查看详情及可用的回放。

![会话审计：各协议的会话状态、命令审计和录像回放入口](docs/images/ui-unified-audit.png)

</details>

## 文档导航

| 我要做什么 | 从这里开始 |
|---|---|
| 安装或迁移服务 | [Docker 部署与密钥轮换](docs/DOCKER.md) · [已有库升级与迁移清单](docs/OPERATIONS.md#数据库初始化与追加升级) |
| 配置第一台主机 | [资产、账号和资源授权](docs/OPERATIONS.md#首次配置与使用) · [审批、规则与字典](docs/ACCESS.md) |
| 连接目标、传输文件 | [SSH 与 Web SFTP](docs/SSH.md) · [数据库控制台](docs/DATABASE.md) · [RDP 与 VNC](docs/DESKTOP.md) |
| 管理审计与备份 | [容量、保留和隔离恢复](docs/STORAGE.md) |
| 参与开发或验收 | [本地启动与测试](docs/DEVELOPMENT.md) · [模块架构](docs/ARCHITECTURE.md) · [界面规范](docs/UI-STYLE.md) |

## Docker 部署

**本地制作安装包**：[社区版打包指南](release/README.md) · [安装、启停与备份](release/templates/README.md) · [更新记录](CHANGELOG.md)。有离线包的用户解压后执行 `bash verify.sh` 和 `sudo bash install.sh`，不用再走下面的源码构建流程。仓库中的脚本不会自动推送镜像或发布 GitHub Release。

免费版默认运行四个容器：`web`（Nginx + Vue）、`server`（Java）、`mysql` 和 `redis`。仅网页入口发布端口，可对接外层 HTTPS 网关，也可[直接由网页容器提供 HTTPS](docs/DOCKER.md#免费版入口和网络)。见[网络拓扑](docs/ARCHITECTURE.md#免费版容器拓扑)。

以下命令仅适用于 Linux 宿主机上的全新部署。已有数据请按[升级清单](docs/OPERATIONS.md#数据库初始化与追加升级)操作。

RDP/VNC 默认启用，但本仓库不分发完整的预编译桌面运行时。构建镜像前请[准备原生构件](docs/DESKTOP.md#原生构件与验收)，或在 Compose 环境中将 `PANORAGATE_RDP_ENABLED` 和 `PANORAGATE_VNC_ENABLED` 设为 `false`。

在源码根目录初始化部署目录，生成独立密钥和初始管理员密码：

```sh
sudo sh deploy/docker/init.sh
```

按[部署文档](docs/DOCKER.md)独立备份主密钥后，再构建并启动：

```sh
docker compose up -d --build --wait --wait-timeout 240
```

默认通过 `http://127.0.0.1:8088` 访问网页，MySQL、Redis 和后端端口不对宿主机开放。对外访问需配置 HTTPS 和实际允许的网页 Origin。**已有数据不得用新主密钥重新初始化。** 恢复、升级和密钥轮换见 [Docker 部署与密钥管理](docs/DOCKER.md)。

首次登录使用 `admin` 和初始化生成的密码，读取方式见[首次安装](docs/DOCKER.md#2-首次安装仅新部署)。随后按[首次配置](docs/OPERATIONS.md#首次配置与使用)添加资产并授权。**管理员也需要显式资源授权才能连接目标。**

## 版本对比

免费版公开源码，自研部分按 [PolyForm Noncommercial 1.0.0](LICENSE) 授权；商用须另行取得[商业授权](COMMERCIAL-LICENSE.md)。商业版包含免费版基础功能，扩展功能以实际交付清单为准。

| 功能 | 免费版（非商用） | 商业版（付费） |
|---|:---:|:---:|
| 资产管理、角色授权与凭据代连 | ✅ | ✅ |
| SSH 网页终端 | ✅ | ✅ |
| Web SFTP（终端内嵌或独立文件会话） | ✅ | ✅ |
| SSH 客户端（如 Xshell）终端 | ❌ | ✅ |
| 数据库网页控制台（MySQL / PostgreSQL / 单机 Redis） | ✅ | ✅ |
| RDP / VNC 网页桌面 | ✅ | ✅ |
| RDP / VNC 客户端桌面 | ❌ | ✅ |
| 登录时段与审批、SSH / 数据库命令管控 | ✅ | ✅ |
| 会话与命令审计、SSH / 桌面录像及数据库事件回放 | ✅ | ✅ |
| Docker 部署与离线备份恢复 | ✅ | ✅ |
| 跨入口托管账号共享 | ❌ | ✅ |
| 原生数据库客户端代理 | ❌ | ✅ |
| Web 应用访问（云浏览器、应用代理与凭据代填） | ❌ | ✅ |
| 目标账号远程改密与定时批量改密 | ❌ | ✅ |
| 集中审计报表与告警联动 | ❌ | ✅ |
| 协议、应用定制与部署支持 | ❌ | ✅ |

LDAP、RADIUS、集群路由和故障接管属于规划项，不是本仓库的交付能力。免费版网页不提供原生 SSH 凭据签发入口，保留的服务端监听默认关闭。

## 技术栈与功能边界

源码开发版本为 `0.1.0-SNAPSHOT`，本地发行版以 [VERSION](VERSION) 为准。后端采用 JDK 21、Spring Boot 4.1.2，按 Maven 模块组织并打包为一个服务；前端采用 Vue 3 和 Element Plus。业务数据与审计索引使用 MySQL，登录态等缓存使用 Redis，录像存放于本地持久化目录。见[架构说明](docs/ARCHITECTURE.md)。

- **SSH**：支持网页终端内嵌文件面板和不启动 Shell 的独立 [Web SFTP](docs/SSH.md#web-sftp)。文件权限默认关闭，使用前需登记可信主机指纹并单独授权；不支持原生 SFTP 客户端。
- **远程桌面**：RDP/VNC 支持按账号授权的双向文本剪贴板；RDP 使用临时交换盘，VNC 使用同一资产 IP 单独授权的 Web SFTP。见[网页桌面配置](docs/DESKTOP.md)。
- **密码管理**：免费版可设置平台用户初始密码、维护托管凭据，不提供平台用户改密或重置，也不会修改目标账号的实际密码。
- **存储与恢复**：提供录像容量保护和离线备份恢复工具；到期录像清理默认关闭，真实 MySQL 恢复仍需验收。见[存储与备份](docs/STORAGE.md)。

## 使用与许可

PanoraGate 自研部分采用 **[PolyForm Noncommercial 1.0.0](LICENSE)**，源码公开。个人非商业用途及许可证列明的机构用途可按协议使用；企业内部业务运维、客户交付和收费服务等商业用途须另行取得[商业授权](COMMERCIAL-LICENSE.md)。

向他人提供受该协议约束的代码时，须随附协议全文（或官方链接），以及 `LICENSE` 中以 `Required Notice:` 开头的声明。

第三方代码沿用各自的许可证，不受 PanoraGate 自研部分的非商业限制。

### 第三方来源与声明

- 平台基于 RuoYi-Vue 和 RuoYi-Vue3，保留[若依 MIT 声明](LICENSES/RuoYi-MIT.txt)。
- 终端与浏览器组件：[Termux 许可与 NOTICE](panoragate-fortress/panoragate-protocol/panoragate-protocol-ssh/src/main/resources/META-INF/third-party/termux/) · [pako 许可](panoragate-ui/src/utils/vendor/pako.LICENSE)。
- 桌面模块：[来源文件摘要](docs/desktop-upstream-manifest.json) · [RDP 构建](panoragate-fortress/panoragate-protocol/panoragate-protocol-rdp/README.md) · [原生录像与依赖](panoragate-fortress/panoragate-native-audit/README.md)。摘要记录迁入时的文件，不是发行包清单。分发前需按实际打包的 FreeRDP、FFmpeg / libx264 等构件核对许可证、NOTICE、构建选项及对应源码。
