# 架构约定

## 部署模型

控制面与普通运维业务采用单体多模块，一个 Spring Boot 主进程装配平台、资产、授权、审批、审计和协议模块。当前已装配平台、资产授权、SSH 网页和原生会话、登录审批、命令策略与本地审计录像。MySQL、PostgreSQL、Redis 单机网页运维及社区 RDP/VNC 桌面入口已接入；企业扩展按后续阶段迁入。

```mermaid
flowchart TB
    UI[Vue 3 管理界面] --> Server[panoragate-server 单一启动入口]
    Server --> Framework[framework 鉴权和基础配置]
    Framework --> System[system 用户角色和平台服务]
    System --> Common[common]
    Server --> SPI[spi 业务契约]
    Server --> Core[core 资产、托管账号和资源授权]
    Core --> SPI
    SPI --> Domain[domain 实体及 DTO]
    Domain --> Common
    Server --> SSH[protocol-ssh MINA 与 VT 审计]
    SSH --> SPI
    Server --> DB[protocol-database JDBC 与 RESP2]
    DB --> SPI
    Server --> RDP[protocol-rdp FreeRDP JNI]
    RDP --> SPI
    Server --> VNC[protocol-vnc Java RFB]
    VNC --> SPI
    VNC --> Media[media 每会话独立 JVM]
    Server --> Net[net PROXY protocol]
```

`panoragate-core` 已加入 reactor，通过本地 Mapper 管理资产和授权，不依赖外部资产微服务。core 实现 `ConnectionTargetResolver` 及授权、凭据执行和审计服务。server 会话编排器消费本地凭据上下文后直接建立协议运行时；协议模块只依赖 SPI，不获得解密服务或 core Mapper。server 同时负责 HTTP、WebSocket、原生 SSH 的登录态验证及一次性凭证编排。原生 SSHD 与目标 SSH 客户端都位于 protocol-ssh；两种入口共享 SshSessions 的会话限额、持续授权、审计录像和终止接口。原生每条 TCP 连接只允许一个交互 PTY shell。平台登录权限与资产资源授权分别判断，页面隐藏或菜单权限不能替代服务端资产授权。

资源授权是一条完整的“角色 × 入口 × IP × 托管账号”记录，不允许将不同授权记录中的 IP 与账号拼接成新权限。角色、成员、平台用户、资产、入口、IP 的有效状态都在查询时校验；平台超级管理员也必须获得显式资源授权。数据库复合外键确保 IP 和账号属于相应资产及入口。

凭据执行上下文只在服务端进程中签发，绑定已验证用户、入口、IP、协议与账号，30 秒有效且单次消费；使用前重新读取当前授权。上下文与解密后的凭据禁止 Jackson 序列化，HTTP 不提供明文密码读取接口。SSH 会话在连接、输入前和每 2 秒检查在线登录态、完整授权、时段和策略版本，审批只在首次连接消费。票据与凭据上下文均不能绕过服务端持续校验。

数据库网页入口由 DatabaseSessions 持有连接与登录态，协议模块只接收已授权目标及解密参数。每 5 秒和操作前后持续检查授权、目标、凭据版本、策略与登录有效性，审批绑定快照并单次消费。SQL 与 Redis 返回有资源边界，详见 DATABASE.md。

## 存储约定（2026-11-13）

业务数据与协议审计统一使用 MySQL。SSH、数据库、RDP/VNC 各自维护会话及权限，所有离散审计事件经 core 的 `FortressAuditService` 写入 `pg_fortress_audit_event`，按来源和会话隔离查询；尝试与结果使用同一关联编号。写入采用独立事务，需先保存 ATTEMPT 的操作在审计成功后才发送到目标。录像仍独立存储，不引入旧 ClickHouse 数据源。

协议模块以 Spring Bean 注册 `FortressProtocol`，统一提供协议名、所属类型和托管账号参数。资产入口、命令规则和审计筛选查询同一注册表。数据库模块仿照参考项目的 `PluginFactory` / `AbstractJdbcPlugin`：`DatabaseConnector` 按协议选择 `DatabasePlugin`，共享 JDBC 连接及结果处理，Redis 保留独立的 RESP 实现。增添 JDBC 协议只需提供适配器、参数定义和驱动；当前前端协议入口选项仍独立维护。SSH 与桌面会话保留各自的传输、运行时和录像逻辑。

完整终端输出保存为本地 cast 录像，后续视频等大文件也与关系数据分开存储；MySQL 保存必要的索引、归属、状态及审计事件，不承载完整录像二进制。当前 SSH 录像由服务端会话 UUID 定位文件，状态保存在会话表。Redis 用于平台登录态等缓存，不作为审计记录或录像的持久存储。

首发按单机部署使用独立持久化录像目录，不把 MinIO 或其他对象存储作为安装前提。本地录像持续沿用先写入并同步磁盘、再交付输出的约束，以及录像失败时终止会话的处理。MySQL 审计失败同样阻止相关命令执行；后续存储扩展不能降低这些要求。

当出现多节点共享录像、独立归档或专门的保留需求时，再评估 S3 兼容对象存储作为可选实现，具体产品另行选型。当前已实现本地录像总量/剩余空间保护、服务日志预警、默认关闭的保留期清理，以及离线备份校验和新目标恢复工具；详见 STORAGE.md。对象存储适配、外部告警、MySQL 审计表归档与真实数据库恢复演练仍待完成。

原 smart-monitoring 数据源与录像存储保持原状。本次确认的是新工程存储选型，未连接旧库执行 CK 数据导出、MySQL 导入或历史录像搬迁；旧数据转换需要单独实现并校验。

## 重任务继续沿用当前系统设计

这里保留现有系统的进程边界，不引入一套独立业务微服务：

- 云浏览器由主服务管理会话，受控 Chromium 与 Linux 图形环境保持会话隔离。
- 视频编码由会话专属媒体 JVM 承担，通过管道传递帧、命令及状态；媒体失败与重启由会话管理器处理。
- RDP/VNC 通过原有桌面运行时契约接入媒体管道，协议插件实例与队列必须按连接隔离。
- 授权、凭据解析、审批、审计和会话归属由主服务判断，子进程只获取该会话需要的最小执行材料。

第十批已装配 FreeRDP JNI、Java RFB、H.264/WebRTC 和媒体 JVM，桌面运行时仍由主服务编排。RDP 使用 JPEG 矩形经已认证 WebSocket 交付，VNC 经媒体子进程编码并通过 WebRTC 交付；键鼠统一走 WebSocket。保留旧 JNI 包名的兼容层匹配现有二进制导出符号，其余业务代码使用 com.panoragate。媒体环境变量采用白名单，不继承平台数据库密码、Token 密钥或凭据主密钥。Chromium/云浏览器尚未迁入。

桌面会话先建立 MySQL 审计和本地录像预留，再连接目标；连接前、输入前及每两秒重查授权和登录。桌面会话使用 `pg_desktop_session`，离散事件写入公共审计表；RDP 和 VNC 录像仍由桌面录像服务管理。重启将遗留在线会话标为失败及录像不完整。当前桌面目录独立配额并预留整份会话预算，没有自动到期清理，详见 DESKTOP.md。

## 认证与文件边界

主服务使用若依单体的 Spring Security 与 Token/Redis 登录态。身份从已验证 Token 中取得，不信任外部传入的 `user_id`、`username`、`user_key`。无认证请求返回 HTTP 401 和 JSON `code=401`。

默认客户端地址读取 Servlet 的 `remoteAddr`，忽略客户端直接提交的转发头。通过反向代理部署时，只有在网络限制及可信代理配置完成后才启用 Tomcat 的受信代理地址重写，不能直接把任意 `X-Forwarded-For` 当成授权依据。PROXY protocol 工具本身也不能证明发送方可信；本批原生 SSHD 不启用 PROXY protocol 或来源头解析，审计使用实际 TCP 对端；经四层代理接入时记录代理地址，不能将其声称为原始客户端 IP。

平台公开头像路径仅为 `/profile/avatar/**`，用于现有管理界面头像显示。其他存储路径不匿名开放。SSH 录像位于平台文件根目录之外，构造时拒绝将其放入 ruoyi.profile；只通过当前用户归属或 fortress:ssh:audit 校验后的接口读取，不使用普通 /profile 文件路径。数据库密码、Token 密钥、目标凭据主密钥通过进程环境变量注入。当前凭据主密钥配置与严格解密失败处理已实现；轮换、旧数据转换及真实 MySQL 完整恢复演练仍待完成。

堡垒机写接口只绑定显式请求模型，账号查询仅返回元数据。写操作的管理日志不保存请求体、响应体及可能夹带敏感数据的异常详情。堡垒机 JSON 不经过会改变密码字符的 HTML 清洗过滤器，页面通过 Vue 文本绑定输出元数据。账号表单关闭或离开时清空敏感输入，不将密码写入 Cookie、浏览器持久存储或请求防重缓存。

## 社区与企业扩展

社区核心定义稳定 SPI，社区协议范围包含 SSH、RDP、VNC 及数据库网页运维。RDP/VNC 所需桌面运行时、媒体编码和会话子进程随社区功能提供。企业模块按原生数据库代理、复杂应用、自动化与运营能力扩展，并由企业发行包显式装配。两版共享鉴权、凭据保护、审计失败处理与安全修复要求。当前没有实现企业授权服务、许可证校验或集群路由；不会用内置空实现伪装这些能力。
