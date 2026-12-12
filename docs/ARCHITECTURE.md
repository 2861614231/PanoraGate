# 架构与数据流

PanoraGate 是单节点、多模块应用。`panoragate-server` 通过 `com.panora.gate.PanoraGateApplication` 启动一个 Spring Boot 主进程。主进程负责登录、授权、审批、协议会话和审计；桌面录像编码、解码与校验可启动独立工作进程。开发与运行条件见[开发指南](DEVELOPMENT.md)。

## 模块边界

```mermaid
flowchart LR
    UI[Vue 管理界面与工作台] -->|HTTP / WebSocket| Server[panoragate-server]
    Server --> Platform[framework / system / common]
    Server --> Core[core 资产与授权]
    Server --> Protocol[protocol SSH / database / RDP / VNC]
    Core --> SPI[spi / domain]
    Protocol --> SPI
    Core --> MySQL[(MySQL)]
    Platform --> Redis[(Redis)]
    Platform --> MySQL
    Protocol --> Targets[运维目标]
    Server --> Disk[本地录像目录]
    Disk --> Audit[native-audit 离线处理]
```

| 代码入口 | 职责 |
|---|---|
| [panoragate-ui](../panoragate-ui/) | 管理页面、权限路由、终端、图形 Worker 和回放 |
| [panoragate-server](../panoragate-server/) | HTTP、WebSocket、一次性票据、会话编排和应用启动检查 |
| [framework](../panoragate-framework/) / [system](../panoragate-system/) / [common](../panoragate-common/) | Spring Security、平台用户与角色、菜单、字典及公共类型 |
| [core](../panoragate-fortress/panoragate-core/) | 资产、堡垒机角色、规则、托管凭据、`ConnectionTargetResolver` 和统一审计 |
| [spi](../panoragate-fortress/panoragate-spi/) / [domain](../panoragate-fortress/panoragate-domain/) | 协议契约、账号参数定义、实体与 DTO |
| [protocol](../panoragate-fortress/panoragate-protocol/) | SSH 与 VT、JDBC 与 RESP2、FreeRDP JNI 与 RFB；通过 SPI 接入，不直接使用 core Mapper 或解密服务 |
| [native-audit](../panoragate-fortress/panoragate-native-audit/) | 原生录像编码、恢复与 MP4 校验；JNI 兼容包保留 `com.monitoring` 导出名 |

## 一次连接如何建立

1. **身份**：平台验证 Token 与 Redis 登录态。菜单只控制页面访问，服务端单独检查堡垒机角色及完整资源授权，平台管理员也不例外。
2. **目标**：按入口、IP 和账号或手动登录方式匹配授权，再校验策略与[登录审批](ACCESS.md#登录审批)。托管凭据只在服务端解密使用，单次凭据上下文不等于可重复使用的审批窗口。
3. **会话**：SSH、桌面通过短期单次票据建立 WebSocket；数据库由 `DatabaseSessions` 持有目标连接。审批不替代持续授权：SSH 和桌面在输入前及每 2 秒、数据库在操作前后及每 5 秒复核。退出或撤权不会撤回已经到达目标的操作。
4. **审计**：按协议维护会话，命令及桌面事件关联统一事件表，文件操作另记。需预先写入尝试事件的操作，在审计失败时不得发往目标。不同协议的回放证据见[存储说明](STORAGE.md#数据划分)。

## 实时画面与录像

- [SSH](SSH.md) 将终端输出写入本地 cast。独立 Web SFTP 不启动 Shell，也不生成终端录像。
- [数据库](DATABASE.md) 用审计事件重建命令与结果，不重放执行，也不采集屏幕视频。
- [网页桌面](DESKTOP.md#图形链路) 通过 WebSocket 发送图形记录，由浏览器 Worker 绘制。RDP 的在线 SMRG 显示流与 SMRP 协议源分离；VNC 使用 RFB 矩形和 SMVA 源记录，不走 WebRTC。源数据先进入有界队列，异步落盘，硬退出可能损失尾部。后台任务根据源文件生成并校验 MP4，恢复片段不标记为完整录像。

## 认证与文件边界

主服务使用若依单体的 Spring Security 与 Token/Redis 登录态。身份从已验证 Token 中取得，不信任外部传入的 `user_id`、`username`、`user_key`。无认证请求返回 HTTP 401 和 JSON `code=401`。

默认客户端地址读取 Servlet 的 `remoteAddr`，忽略客户端直接提交的转发头。通过反向代理部署时，只有在网络限制及可信代理配置完成后才启用 Tomcat 的受信代理地址重写，不能直接把任意 `X-Forwarded-For` 当成授权依据。PROXY protocol 工具本身也不能证明发送方可信；原生 SSHD 不启用 PROXY protocol 或来源头解析，审计使用实际 TCP 对端；经四层代理接入时记录代理地址，不能将其声称为原始客户端 IP。

平台公开头像路径为 `/profile/avatar/**`。SSH、桌面录像及 RDP 临时交换目录均须在 `ruoyi.profile` 和 Web 静态根之外，下载与回放通过校验会话归属或审计权限的接口。凭据主密钥与 Token 签名密钥相互独立；Docker 通过受保护的文件注入，主密钥支持[离线手动轮换](DOCKER.md)。

堡垒机写接口只绑定显式请求模型，账号查询仅返回元数据。写操作的管理日志不保存请求体、响应体及可能夹带敏感数据的异常详情。堡垒机 JSON 不经过会改变密码字符的 HTML 清洗过滤器，页面通过 Vue 文本绑定输出元数据。账号表单关闭或离开时清空敏感输入，不将密码写入 Cookie、浏览器持久存储或请求防重缓存。

## 免费版容器拓扑

[基础 Compose](../compose.yml) 只有四个常驻服务。管理界面与后台分镜像构建；前端构建阶段使用 Node，运行时由 `web` 内的 Nginx 托管 Vue 静态资源。业务、协议会话与授权仍在单个 Java 进程中，不需引入微服务注册中心。

```mermaid
flowchart LR
    Client[浏览器 / 已有 HTTPS 入口] -->|edge：唯一发布端口| Web[web · Nginx + Vue]
    Web -->|service：API / WebSocket / 文件流| Server[server · Java 21]
    Server -->|data| SQL[(mysql)]
    Server -->|data| Cache[(redis)]
    Server -->|assets：出站| Targets[已授权运维目标]
    Server --> Disk[平台文件 / 日志 / 录像]
```

| 项目内网络 | 成员 | 用途 |
|---|---|---|
| `edge` | `web` | 发布 HTTP 或 HTTPS。默认仅绑定宿主机回环地址 |
| `service`（内部） | `web`、`server` | 只让平台前端与后端共享这条网络，后端名为 `server:8080` |
| `data`（内部） | `server`、`mysql`、`redis` | 数据库和缓存不加入 `edge`、`service` 或 `assets`。离线 `rotate-credential-key` 按需加入 `data` |
| `assets` | `server` | 为后台向 SSH、桌面、数据库目标发起连接提供独立出口 |

`init-secrets` 与 `rotate-token-secret` 使用 `network_mode: none`。网络按 Compose 项目隔离，不设置固定网络名、容器名或静态 IP。容器间隔离不等于出站白名单：`edge` 和 `assets` 都有默认路由。生产环境应在宿主机或上游防火墙禁止 `web` 直连资产网段，并只允许 `server` 访问批准的目标和端口。能访问 Docker 守护进程的管理员不在隔离边界内。

### 独立版本的扩展边界

免费版只转发平台流量，**没有**应用代理、凭据代填、云浏览器、应用访问域名或对应管理接口。保留[独立 Compose 示例](../deploy/docker/extensions/compose.proxy.example.yml)校验网络组合，不自动加载，也不提供镜像。未来由独立发行包提供 OpenResty 服务、受控内部鉴权接口及应用域名的单独虚拟主机；不要让应用与管理平台共用浏览器源或 Cookie。需要云浏览器时按会话单独隔离，不把 Chromium 加入基础镜像。

示例中 `app-inlet` 连接入口与代理，`app-control` 连接代理与 Java，`app-egress` 只作为代理访问应用的出口。代理不加入 `data` 或 `assets`，不接触平台密钥、数据库、录像和 Docker socket。网络本身不限制 HTTP 路径；独立版本仍须另行实现服务身份认证、内部接口访问控制、目标白名单与撤权机制。免费版不包含这些业务逻辑。

## 部署限制

MySQL 持久化业务和审计索引，Redis 只承担登录态与缓存，本地持久化目录保存平台文件和录像。一个录像目录只允许一个写入实例，不支持用共享磁盘直接扩成集群。ClickHouse、MinIO 和云浏览器均不是运行前提。保留的原生 SSH 服务端代码默认关闭，不代表免费版提供客户端入口。见[版本对比](../README.md#版本对比)。
