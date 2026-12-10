# 迁移验收记录

验收更新：2026-11-16。环境：JDK 21.0.12.1、Node.js 24.22.2、npm 11.19.1。后端固定 Spring Boot 4.1.2，前端使用 package-lock.json 锁定依赖。以下按批次保留历史记录，当前结果以第十批为准。

## 第一批平台验证，继续保留

原有 15 项测试：严格整数反序列化 3 项，PROXY protocol 回归 1 项，首次管理员/密码/Token 配置 6 项，客户端地址可信边界 1 项，真实 Spring Security 过滤链 4 项。

PROXY protocol 单项包含 17 个场景、38 个断言。平台测试覆盖匿名、伪造身份头、格式错误与篡改 Token 返回真实 HTTP 401，有效 Token 通过；首次 BCrypt 管理员密码只初始化一次，短 Token 密钥及缺失初始化配置严格失败；客户端地址忽略不受信的转发头。

## 第二批新增验证

| 测试集 | 数量 | 验证内容 |
|---|---|---|
| FortressCoreIntegrationTest | 13 | 真实 V002、Mapper SQL、Spring 事务；资产/IP/入口原子创建、IPv4/IPv6、失败回滚、账号加密、安全序列化、参数严格校验、密码保留、禁止跨入口移动、完整授权组合、跨角色隔离、所有启用状态、撤销/删除清理、一次性上下文和过期、密文篡改及主密钥错误 |
| FortressWebSecurityTest | 7 | 真实 Security 过滤链及方法权限，身份源于 Token、拒绝身份头伪造、无菜单权限 403、输入错误 400、数据库错误 409 且不回显敏感内容、凭据字符保持、所有写接口禁用请求和响应日志负载 |
| ApplicationAssemblyTest | 第四批累计 7 | 使用生产启动类、真实组件扫描、Druid 数据源、全部 Mapper 和事务；执行平台/业务/菜单 SQL，首次管理员初始化，建立资产→账号→角色→成员→授权→执行凭据→删除的完整本地服务链，并加入下述真实 HTTP/WebSocket 回归 |

第二批历史基线为 36 项测试。第三批最终根工程 `mvn verify`：父工程及 9 个后端模块构建成功；**128 项测试通过，0 失败、0 错误、0 跳过**，生成可执行 panoragate-server/target/panoragate-server.jar。

第二批前端 `npm ci` 与构建基线保留；第三批增加固定版本 @xterm/xterm 6.0.0 / @xterm/addon-fit 0.11.0 并更新 package-lock.json，`npm run build:prod` 通过。SSH 策略、网页终端、审批、会话、命令审计及 cast 回放均进入生产构建。账号密码不进入持久浏览器存储，请求 API 禁用密码请求防重缓存，响应错误只抛出安全消息以避免 Axios 请求配置中的凭据被浏览器日志打印。

## 第三批 SSH 新增验证

| 测试集 | 数量 | 验证内容 |
|---|---|---|
| SshCliCompatibilityTest / SshCommandAuditorMarkerTest / TerminalAuditBridgeTest / TerminalInputControllerTest / VtReplayTest | 69 | 旧 VT 回归迁入；终端回显确认、设备 CLI、分页/确认/隐藏输入、未知命令拒绝、粘贴/控制字符、Unicode/分片、备用屏、尺寸和合成 cast 回放 |
| SshTerminalIntegrationTest | 4 | 本机临时 MINA SSH 服务、独立合成主机密钥和回显 shell；真实 SSH 认证、中文输出、命令拒绝、先审计后回车、resize、指纹不匹配时密码认证次数为零、审计失败不执行、录像失败不交付未录输出 |
| SshCoreIntegrationTest | 8 | 未改写 V004、真实 Mapper；IP/端口信任绑定、黑白名单、策略版本与撤权、时区/日期/星期/分钟限制、自批拒绝/过期/版本变化、并发审批只有一次成功、归属与历史保留、cast 录像/路径/容量/输入保护、SQL 失败与重启中断状态 |
| SshTicketsTest | 5 | 30 秒票据、原子单次消费、Origin/网络对端、Redis 登出/菜单权限撤销、实时数据库授权、仅 header 票据握手、拒绝 JWT/查询参数、数量限制、严格过期和空 Origin |
| SshWebSecurityTest | 5 | 真实 Security 过滤链；匿名/伪造身份拒绝、当前用户和网络对端来源、票据 no-store、不具备管理/审批权限时 403、审计归属及全部审计权限、票据不进入操作日志 |
| ApplicationAssemblyTest 新增场景 | 1 | 生产 Spring Boot 入口绑定本机随机端口；实际 HTTP 签发、原生 JDK WebSocket 握手、临时 SSH 服务、命令执行与拒绝、票据重放拒绝、完整 SQL 审计、撤权/登出断会话、实际认证 HTTP cast 下载、删除资产后保留审计 |

第三批新增 92 项测试，合计 128。完整装配使用实际内嵌 Tomcat 11 与 WebSocket 升级，不以直接调用 Controller 替代网络链路；Redis 仍是测试替身，远端 shell 为只做合成回显的 Java Command，不启动系统命令。

## 第四批原生 SSH 新增验证

| 测试集 | 新增数量 | 验证内容 |
|---|---|---|
| NativeHostKeyTest | 3 | 真实 OpenSSH ECDSA 文件加载、重复加载指纹稳定且文件不变、缺失或损坏不生成替代密钥、其他用户可读或可改时拒绝 |
| NativeSshServerTest | 5 | 实际本机原生 SSH 连接；错误用户/密码、无 PTY 及伪造 TERM、exec/SFTP、TCP 正反向转发、多通道拒绝；字节分片、窗口变化、提示符停顿、指纹不匹配时认证次数为零 |
| NativeSshTokensTest | 8 | 60 秒凭证、单次消费、签发/认证/shell 的登录态与资源校验、严格过期、批准只在 shell 消费、登出/撤权/菜单权限、Origin、数量和尺寸限制、调试输出脱敏 |
| NativeSshGatewayTest | 4 | 默认关闭不加载密钥/不签发、启用但缺失密钥不创建、禁止放入平台公共文件存储、公告地址拒绝命令元字符 |
| SshWebSecurityTest | 1 | 生产认证过滤链与方法权限；原生签发匿名 401、无菜单 403、忽略伪造身份、no-store、签发无操作日志注解且响应对象调试输出脱敏 |
| ApplicationAssemblyTest | 5 | 真实 HTTP 签发→原生 SSH→临时合成目标→SQL/cast：审批原子单次消费、凭证重放、Unicode 字节分片、命令拒绝、resize、HTTP 强制关闭及管理日志落库、在线撤权/登出、原生与网页共享 5 会话上限、SQL/录像失败不执行命令 |

第四批新增 26 项，累计 **154 项通过，0 失败、0 错误、0 跳过**。根工程 mvn verify 成功，保留第三批全部 128 项基线；管理日志兼容性修正后再执行 ApplicationAssemblyTest 全部 7 项成功，主机密钥 ACL 加固后复验 3 项并重新打包成功。前端 npm ci、npm run build:prod 成功，新增凭证弹窗与入口列进入生产构建。

上述网络测试绑定 127.0.0.1 随机端口，只使用合成凭据及 Java 回显目标；没有启动系统 shell 或连接既有 SSH 资产。MINA 客户端的真实加密网络测试不等于安装版 OpenSSH/Xshell/PuTTY 验收。主机密钥权限测试在本机 Windows ACL 上通过；类 Unix 分支仍需部署验证。单机 100 活动会话、128 TCP 连接和输出背压阈值已配置，本批未做满容量/背压压力测试，也未验证可用性集群。

## 数据库测试说明

核心集成测试使用独立 H2 2.4.240 MySQL 模式，直接执行未改写的 V002。使用实际外键、唯一约束和事务检查数据关系，未连接现有数据库。

全量装配测试执行 V002 至 V007 原脚本；平台 V001 的测试副本仅将 MySQL SYSDATE() 改为 CURRENT_TIMESTAMP，并去掉 H2 不支持的一个索引注释。生产 SysUserMapper 的管理员初始密码设置与 SysOperLogMapper 的操作日志插入使用 MySQL 同样支持的 CURRENT_TIMESTAMP；装配测试会等待并检查关闭会话的实际管理日志，验证请求/响应负载为空。H2 特有的约束表达式对创建连接的引用通过在测试期间保留该连接处理；不修改业务 SQL 绕过约束。Redis 仍使用测试替身。

完整装配测试发现并修复了生产 MyBatis 配置未开启驼峰映射的问题，确保资产、IP、入口和授权关联字段可以在实际装配中还原。

## 当前验证边界

没有使用真实 MySQL/Redis 完成部署运行，也未完成实际浏览器登录与页面交互验收。前端生产构建不是端到端浏览器测试。SQL 的 MySQL 部署权限、DDL 变更、并发行为及备份恢复仍需目标环境验证。

已进行本机临时 SSH 服务上的真实加密传输、HTTP/WebSocket 与审计不可写验证，并验证合成 cast 的 VT 解码和认证下载。没有连接现有真实 SSH 目标或 Linux/网络设备 shell，也未进行浏览器端可视终端和播放器验收；数据库/桌面会话、实际 OpenSSH/Xshell/PuTTY 客户端以及国产数据库/操作系统适配尚未验证。终端行规则的编辑器/脚本语义限制见 SSH.md，不能宣称为操作系统命令沙箱。

主密钥轮换、旧密文转换、自动 SQL 版本追踪、旧资产及历史数据迁移尚未实现，不能对外宣称完整堡垒机已验收或可直接替换原生产系统。

构建仍有上游依赖弃用、Mockito 动态 Agent、编译器注解处理和部分前端包体积提示；它们不影响本批构建通过，但正式发布前仍需完成依赖与交付检查。

## 前端依赖审计记录

2026-11-12 在固定 package-lock.json 上执行 npm audit，报告 18 项：高危 10、中危 8、严重 0。包含现有直接依赖 axios、vue、js-cookie、vite，以及 echarts、图标插件和传递依赖。原始报告见 npm-audit-2026-11-12.json。此批没有变更这些依赖版本，也没有把构建成功当作依赖安全验收；公开发布前需单独升级和验证受影响依赖。

## 第五批：审计与录像存储交付基础，2026-11-13

新增后端验证：

| 测试 | 新增数量 | 内容 |
|---|---|---|
| LocalRecordingStorageTest | 5 | 并发共享总量、孤立文件计量、磁盘空闲保护、活跃文件/下载租约保护、目录独占与安全失败 |
| SshCoreIntegrationTest | 3 | 实际 Mapper 保留查询、仅清理过期已结束录像、保留命令审计、下载中的待清理状态、最终 SQL 更新失败后的重试、错误配置拒绝 |
| SshWebSecurityTest | 1 | 存储接口独立权限、匿名/普通审计拒绝、状态响应不缓存 |
| ApplicationAssemblyTest | 1 | 真实 HTTP 存储查询、V007 原脚本与菜单权限、默认关闭清理、不暴露目录路径 |

完整后端 mvn verify 通过，共 164 项测试，无失败、错误或跳过。目录锁加固后复验 LocalRecordingStorageTest、SshCoreIntegrationTest、SshWebSecurityTest、ApplicationAssemblyTest 共 31 项并重新打包通过。前端 npm ci --offline 与生产构建通过；固定依赖版本未变，既有 18 项依赖告警仍见上述审计记录。Python 工具的 11 项测试全部通过。

Python deploy/tests/test_backup.py 包含 11 项测试，覆盖本地文件备份/校验/隔离恢复、文件篡改/路径越界、重复/多余文件与硬链接、既有目标拒绝、活跃会话及自建数据库对象拒绝、源文件变化、失败导出无完成清单以及跨进程字节锁。MySQL 客户端调用使用测试替身，未连接真实数据库，不能将其称为真实 MySQL 恢复演练。Windows 目录保护 ACL 与跨 Python 进程锁已在本机测试中执行；另以打包后的实际 Java LocalSessionRecorder 和 Python 工具验证跨语言互斥：Java 拒绝第二所有者后仍阻止 Python 进入，Java 关闭后 Python 可获取锁。Linux 部署仍待目标环境验证。

本批不处理旧 CK 导入，不新增对象存储、协议连接器或外部告警服务；容量吞吐、真实磁盘不足、真实 MySQL DDL/并发/恢复和浏览器视觉验收仍待完成。

## 第六批：社区数据库网页运维，2026-11-13

本批 Java 测试在第五批 164 项基础上增加 40 项，累计 **204 项通过，0 失败、0 错误、0 跳过**。最后一次完整根工程 mvn verify 通过 203 项；随后统一 PostgreSQL JVM truststore，新增一项 TLS 默认值回归并复跑数据库协议测试 22 项，通过后重新打包全部依赖及可执行 JAR。最终报告集合为 204 项，无未运行的新增用例。

| 测试集 | 本批新增数量 | 验证内容 |
|---|---|---|
| DatabaseProtocolTest | 22 | SQL 单语句/注释/引号分帧；Redis 引号、空参数及状态命令拒绝；H2 查询/更新/null/结果限额；本机真实 RESP2 ACL 认证、选库及带空格参数；超大/嵌套/残缺响应；目标 URL 注入拒绝；JDBC TLS 默认值、JVM 信任来源及危险属性关闭 |
| DatabaseCoreIntegrationTest | 5 | 原始 V002/V008 业务表和真实 Mapper；精确授权、凭据/端口/策略版本及撤权；审批归属、禁止自批、单次消费、并发消费、目标快照和时段；数据库审计关联、重启及资源删除后历史保留 |
| DatabaseSessionsTest | 10 | 先尝试审计后执行、结果审计后返回；审计故障阻断；用户与原始登录绑定、登出、规则/分帧拒绝、会话限额、并发命令隔离；目标错误脱敏、UNKNOWN 和不重试；关闭收尾失败重试 |
| ApplicationAssemblyTest | 3 | 实际 HTTP 和生产 Security/组件/Mapper/事务；三种协议由测试连接器提供 H2/合成结果；独立连接可见已提交 ATTEMPT 后目标才执行；no-store、托管凭据不返回、方法权限403、未授权账号403、撤权关闭；真实审计表约束制造尝试/结果写入失败并验证阻断 |

完整装配执行 V002 至 V008 原始脚本，V001 测试兼容处理沿用前述约定。H2 DDL 连接保留至测试结束，避免约束引用已关闭连接；未修改生产脚本绕过约束。新协议模块只依赖 SPI 与驱动，最终仍是一个应用 JAR。

前端 npm ci --offline 与 npm run build:prod 通过，新增数据库控制台、策略、登录申请、审批、会话与分页命令审计页面均进入生产构建；依赖锁文件未改动，既有 18 项 npm 漏洞记录保持原样，详见 npm-audit-2026-11-12.json。请求错误仅增加安全 HTTP 状态码字段，不传递 Axios 请求配置或命令载荷。

Python 备份工具 **12 项测试通过**，增加独立的数据库活跃会话拒绝测试，并验证新增审计表检查；MySQL 客户端依旧为测试替身。本阶段未更改录像锁实现，跨 Java/Python 锁互操作证据沿用第五批。

实际 MySQL/PostgreSQL/Redis 服务、TLS CA/认证插件、复杂 SQL/结果兼容性、真实网络超时和取消、大字段内存压力、真实浏览器页面、真实数据库备份/恢复尚未验收。HTTP 的 Redis 目标为合成适配器，真实 RESP2 套接字覆盖在独立协议测试中，不可合并宣称为真实 Redis 服务验收。原生数据库代理、Redis cluster/sentinel、敏感命令审批恢复、生产数据与历史 CK 迁移仍未完成，范围详见 DATABASE.md。

## 第十批：社区 RDP/VNC，2026-11-16

根工程离线 `mvn verify` 通过：父工程及 13 个后端模块构建成功；42 个测试集，共 **368 项 Java 测试，0 失败、0 错误、0 跳过**。前端 `npm run build:prod` 通过；桌面二进制包解析的 3 项 Node 测试及离线备份的 14 项 Python 测试通过。

- 桌面核心测试覆盖完整资源授权、策略时段、审批快照/禁止自批/单次消费、独立 MySQL 审计事务（H2 兼容测试）、重启状态恢复。
- 本地录像测试覆盖私有目录、配额整份预留、目录锁、路径与文件校验、完整/失败状态及审计失败时释放预留。
- 票据/会话测试覆盖已验证身份、Origin/IP/登录绑定、哈希票据单次消费、持续撤权、非法输入拒绝及录像失败终止。服务另外实现输入限速和会话限额，容量与并发压力仍需目标环境验收。
- 真实 Spring Security MVC 过滤链的 5 项桌面接口测试覆盖匿名/菜单权限、身份头不可伪造、跨用户录像拒绝，以及认证范围内的 HTTP Range / no-store 下载。录像在同一个已认证请求中有界流式交付，避免无状态异步二次派发失去认证。
- VNC 的 2 项回环集成测试使用本机临时 TCP RFB 服务，实际执行 DES 密码握手、错误密码拒绝、framebuffer 接收与键盘发送。不是测试替身返回的“连接成功”，也不是对真实业务目标的验收。
- 媒体 26 项测试覆盖本机原生 H.264 编码、MP4 解码、外部帧、队列及进程故障。已直接从最终 Spring Boot JAR 分别运行 RdpRuntimeCheck 和 MediaRuntimeCheck：Windows 随包 FreeRDP 原生库/JNI ABI/上下文生命周期，以及媒体原生初始化/独立 JVM 启停/Boot PropertiesLauncher 均通过，不连接目标。
- 完整应用装配测试包含 V001～V010；H2 夹具仅将 DROP CHECK 替换为 H2 的 DROP CONSTRAINT，交付 MySQL 脚本保持 MySQL 语法。菜单 ID 使用 3030～3033，未改写 V001～V009。

上述不替代真实 RDP/VNC 目标、RDP 域/NLA/证书、VNC 不同服务端、跨网段 ICE/TURN、Linux x86_64/ARM64、浏览器键盘布局、长时/并发/磁盘故障与真实 MySQL 备份恢复验收。当前桌面剪贴板、文本注入、文件交换关闭；不包含云浏览器。协议运行计数尚未导出为 Micrometer 指标。

### 第十批本机部署回读

2026-11-16 已将 909 个源码/文档/资源文件及 JAR/前端产物交付到独立 PanoraGate 工程，共 1237 个文件逐项 SHA-256 核对，保留 .idea、.local、本机密钥、数据和录像。已在真实 MySQL 8.0.46 的 panoragate 库执行 V010，回读确认 4 张桌面表、4 项菜单权限；升级前的 35 张表/166 行本地逻辑快照保存在受限 .local/backups/pre-v010-20261116/database.sql，未进行隔离恢复演练。

使用原 DPAPI 配置启动本机前后端后，真实 MySQL/Redis 15 号库的 **27 项 HTTP 检查全部通过**，覆盖验证码管理员登录、既有 API、RDP/VNC 账号参数、桌面菜单/能力/会话/审批、匿名拦截、管理员无隐式资源授权、非法票据与请求拒绝；测试登录已登出。记录见 .local/runtime/desktop-smoke.log。两种协议本机能力为 ready，但没有配置或登录真实桌面目标，不能据此声称 RDP/VNC 端到端或生产环境验收完成。

## 第十一批：堡垒机菜单分组

2026-11-16 离线 Maven verify 全量 **371 项测试通过**，无失败、错误或跳过；前端生产构建通过，Node 导航/桌面数据 **7 项测试**、Python 备份工具 **14 项测试**通过。

新增 V011 一次性菜单数据迁移，不改写历史 SQL。两项独立 H2 迁移测试核对五组/11 页、已有页面的 ID/组件/路由名/权限及所有按钮/既有角色关联不变，并验证单页、多页、只有根目录和只有按钮的角色只获得必要父目录。完整生产组件装配测试包含 V001～V011，并通过真实 SysMenuService 验证 ParentView、顺序与既有页面路由名。前端测试覆盖仅为已授权页面生成隐藏兼容路由、query/hash 保留、带连字符的三级面包屑、原有二级菜单与不修改菜单对象。

已交付本批源码及前端生产产物，逐项 SHA-256 校验；后端业务源码未变，保留正在运行的原 JAR。本机 MySQL panoragate 库在锁定菜单与角色关联、保存受限快照后，以单个事务执行 V011，提交前回读核对原有页面、按钮和角色关联完整保留。

本机真实 MySQL/Redis 与独立无头 Chrome 的 **24 项检查通过**：菜单接口、11 个侧栏页面和三级面包屑、11 条旧书签跳转及 query/hash、无浏览器运行错误；测试会话已退出。日志见 .local/runtime/menu-smoke.log，菜单结构见 MENUS.md。此批是导航分类调整，不扩大协议功能或更改已有目标授权。

## 第十二批：五个一级目录与规则迁移差异

2026-11-16 离线 Maven verify 全量 **372 项测试通过**，无失败、错误或跳过；Node **10 项测试**及前端生产构建通过。后端业务源码未变，交付保留原 JAR；前端运行代码与构建产物同步更新。

V012 在 V011 后把 3040～3044 提升为 parent_id=0 的 Layout 路由，保留已有页面地址，停用空的外层 3000。新增 H2 迁移用例核对页面/按钮定义和所有角色关联逐项不变；完整生产装配通过 V001～V012，并验证五个原生一级目录及既有页面路由名。只有旧外层或按钮授权的角色仍不会获得其他页面。

首次实际浏览器检查发现旧 `/fortress/approvals` 与新审批中心根路径重复，导致旧书签落到 noRedirect。已将该授权范围内的兼容跳转合并到实际目录路由，保留 Layout / 子页面 / 路由名，不再注册重复路径。新增真实 Vue Router 内存路由跳转用例和无 SSH 审批授权时不生成该跳转的用例。

已备份独立 MySQL 菜单与角色关联，在同一事务内执行 V012，提交前确认全部页面地址、页面与按钮定义、角色关联不变。最终真实 MySQL / Redis 与独立无头 Chrome 的 **24 项检查通过**：接口的五个顶层 Layout、11 个侧栏页面的实际层级和面包屑、11 条旧地址保留 query/hash 跳转，以及无浏览器运行错误；测试登录已退出。结果见 .local/runtime/top-level-menu-smoke.log。

第十二批时旧版独立规则组、全局规则、角色规则绑定和敏感命令审批仍未迁入；本批已通过 V013 和执行链测试完成迁移，详见下一节。

## 第十三批：规则管理与审批链路验证，2026-11-16

staging 工作树的 `panoragate-core` 规则测试通过：**13 项测试，0 失败、0 错误、0 跳过**。

| 测试集 | 用例数 | 验证内容 |
|---|---:|---|
| FortressRuleServiceTest | 8 | 黑名单优先于白名单和审批；白名单未命中拒绝；全局规则与角色规则合并；协议范围；正则配置损坏时拒绝；审核人停用；审核人配置无效；规则 Mapper 异常时拒绝 |
| CommandApprovalServiceTest | 5 | SSH 命令命中后创建待审批单；批准后原子单次消费；重复消费拒绝；审核人撤销后不显示且不能审批；过期审批拒绝 |

规则服务已接入 SSH、MySQL、PostgreSQL、Redis、RDP/VNC 的登录/命令判定入口。V013 生产 SQL 使用 MySQL 8 InnoDB、utf8mb4 和现有 `bus_fortress_role` 外键；`command_text` 使用 `TEXT`，业务层继续限制 16,384 个字符，以兼容 MySQL utf8mb4 单列字节上限。

### 第十三批本机目标回读

已在 `E:\k\dev\PanoraGate` 目标工程同步 39 个规则/审批源码、测试、SQL、前端页面/API 和文档文件，并将目标旧文件备份到工作区 `.local/scratch/panoragate-phase13-target-backup`。目标工程规则测试 **49 项通过**，服务端多模块编译通过，前端 `npm run build:prod` 通过。

2026-11-16 使用真实 MySQL **8.0.46**、`panoragate` 库执行 V013。执行前确认 V012 的 3040～3044 五个一级目录及 5 条角色关联存在；保存受限快照 `E:\k\dev\smart-monitoring\.local\scratch\panoragate-v013-backup-20261116.sql`。V013 共执行 10 条语句，回读确认 5 张规则/审批新表、3 个 `reviewer_ids` 字段、4 个菜单项（3045～3048）及 4 条管理员角色关联均已存在。

本机 Redis `127.0.0.1:6379` 认证和 `PING` 均通过（密码未写入日志）。本次完成的是数据库结构、菜单权限和源码链路迁移；真实目标 SSH/数据库/RDP/VNC 的操作级审批、规则拦截、浏览器页面交互仍需在登录服务后做端到端回归，不能由编译和结构回读替代。


## 第二十批：网页 RDP/VNC 重新迁移，2026-11-23

暂存工程在 JDK 21 / Windows x86_64 执行全模块 Maven verify，通过 **456 项 Java 测试，0 失败、0 错误、0 跳过**（63 个测试类）；已启用 fortress.audit.test-native=true。前端生产构建通过，RDP/VNC Worker 进入独立构建资源。两组 Node 解码器测试共 **14 项通过**。

新增与回归覆盖 RDPGFX、RFB rectangle、源记录强制落盘、CRC/序号与帧边界、VFR 短时画面和尾帧、源恢复、完整 MP4 校验、独立录像子 JVM 的 PID/取消/配额、统一本地目录/会话配额、ACK 验证与权限/审批。完整装配测试补齐 V013/V014 及规则审核人夹具；未改变 SSH 生产行为。最终服务 JAR 通过 PropertiesLauncher 的 RdpRuntimeCheck 与 AuditRuntimeCheck，实际加载 ABI 2，独立工作进程正常退出。

三个无头 Chrome 脚本使用真实 Vue 组件、Worker 与 WebCodecs，在本地模拟传输上验证 RDP H.264 关键/连续帧、VNC 编码/尺寸变化、绘制后 ACK、多键鼠标组合、窗口外释放/失焦、序号缺口拒绝；实际原生编码的 RDP/VNC MP4 与旧 SMRR 回放、RECOVERED 提示和 ObjectURL 释放均通过。脚本位于 panoragate-ui/tests/fortress；回放脚本需要先运行 NativeAuditProcessTest 生成 target/browser-fixtures。

全量日志保存在迁移工作区 .local/scratch/panoragate-phase20-delivery-verify.log，前端为 panoragate-phase20-ui-final.log，浏览器为 panoragate-phase20-{rdp,vnc,replay}-browser.log。来源摘要见 desktop-upstream-manifest.json。

本批无新增 SQL，不修改现有数据库、凭据配置或已运行服务。新源记录和 MP4 使用本地私有目录，审计索引继续使用 MySQL。完成源码与构建产物同步后需重启后端、更新前端并刷新浏览器；已有在线桌面连接需要重新建立。

上述验证没有连接真实 RDP/VNC 目标；NLA/域/证书、生产 HTTPS、不同服务端、键盘布局、长时/并发及故障演练仍需隔离环境验收。Linux x86_64 构件已同步但未在本工程运行，ARM64 不在本批支持范围。未迁移 mstsc 原生代理。


## 第二十一批：RDP 增量缺陷修复，2026-11-24

基于目标当前源码建立独立暂存工程，来源文件逐项比较上一批摘要后迁入 RemoteFX、WebSocket 分块和异常终止修复。未迁移 mstsc 代理；没有新增 SQL，没有改目标数据库或启动/停止既有服务。

Windows x86_64 / JDK 21 的全模块 Maven verify 通过 **469 项 Java 测试，0 失败、0 错误、0 跳过**。新增 13 项包括三项首异常/立即停止、四项分块配置绑定、五项发送大小/连续性/故障/关闭，以及一项通过实际 DesktopSessions 工厂获取通道后的分块集成检查。全量应用装配仍通过。

使用当前迁入的 C++ 源码在独立构建目录重新编译，并运行 smart-rdp-gfx-callbacks。RemoteFX 测试覆盖 surface 尺寸头、连续稀疏更新、两种空瓦片、reset / 删除重建、偏移、审计拒绝及畸形区域/瓦片/量化索引拒绝。前端 **19 项 Node 测试通过**，含 1920×1080 RAW 的 32 KiB 分块重组、跨头、多记录、CRC/序号失败和 FRAME 最后一字节到达前不得确认。

真实 Chrome / Vue / Worker 测试通过：大 RAW 画面经完整 64 KiB 消息与跨头重组、帧末跨消息、实际 H.264 关键/连续帧、画面绘制后 ACK、CRC/序号拒绝和键鼠释放。VNC 浏览器回归通过。原生录像模块额外启用独立 FFmpeg / ffprobe，32 项测试通过（为上述 Java 总数的子集，不重复计数），核对像素和源时间线。原生浏览器夹具改用事务内 surface 建立、持续超过一秒；RDP/VNC MP4 实际像素、旧 SMRR、恢复提示及 URL 释放通过。前端生产构建通过。

打包的 Boot JAR 通过 RdpRuntimeCheck 与 AuditRuntimeCheck，检查随包新 RDP ABI 2 及独立审计进程加载退出。源码二进制和前端产物须配套升级；同一源记录拆成多个完整 WebSocket 消息，不改变磁盘 SMRG 格式。

全量日志：迁移工作区 .local/scratch/panoragate-phase21-verify.log；原生回调：panoragate-phase21-native.log；独立像素/时长：panoragate-phase21-audit-pixels.log；Node：panoragate-phase21-decoder.log；浏览器：panoragate-phase21-{rdp,vnc,replay}-browser.log；前端：panoragate-phase21-ui.log。

发现并保留的边界：原 120ms 合成 MP4 在本机 Chrome 会出现仅呈现初始化画面，独立解码仍能读到后续画面。本批没有修改审计编码/时间线生产逻辑，也没有宣称修复该极短录像问题。完整内容及专项后续事项见 DESKTOP.md。未连接真实 RDP 资产、网关或生产 HTTPS；Windows Server 2012 等实际服务端、NLA/域/证书、长时/并发与 Linux 平台仍需联调。

## 规则可视化配置，2026-11-24

参考全景堡垒机 smart-monitoring-ui-new/src/views/fort/rule/index.vue，将规则组与全局规则的新增、编辑统一为表单弹窗。支持八类规则；命令模式按行添加且保留逗号、正则和多协议，日期支持多段，时段支持跨午夜与秒级值，密码策略配置字符数量和特殊字符范围，审批规则搜索选择有效用户。规则列表显示中文摘要，全局规则增加分页、待保存标记和刷新丢弃确认，继续通过“保存全部”提交。

兼容已有规则内容，编辑时保留未展示的历史字段；协议省略继续表示全部协议。审核人候选接口允许规则编辑者与角色编辑者查询，仅返回启用用户的 ID、用户名和昵称，不授予角色或平台用户管理权限。现有后端规则校验、存储格式与 SQL 保持不变。

规则转换与校验 Node 测试 9 项、FortressWebSecurityTest 的 Spring Security 测试 10 项通过；后端打包与前端生产构建成功。隔离 Chrome 对生产前端完成 27 项检查，覆盖八类规则新增、编辑回填、未添加命令自动纳入提交、审批用户选择、跨午夜时段、全局规则第二页编辑与保存、1280×720 和 390×844 弹窗边界；无页面异常或组件解析警告。浏览器所有写请求均为隔离夹具，未创建或修改本机业务规则。

验收日志在迁移工作区 .local/scratch/panoragate-rule-forms/ 的 ui-build.log、server-test.log、server-package.log、browser-check.log 和 browser-validation.json；command-form.png 为效果截图。更新前文件备份在目标 .local/runtime/rule-form-backup-20261124-164836。源码、前端 dist 与后端 JAR 已更新；刷新前端并重启后端后使用，本批未启动或停止用户运行的服务。
## 规则字典配置，2026-11-24

规则类型、命令协议、匹配方式、星期、时区推荐、日期模式、快捷特殊字符与各协议的常用/高危命令改为读取现有平台字典。命令模板按协议与类别分开，每条命令一个普通字典项，标签与实际命令可分别维护；规则列表、编辑器和角色规则绑定共享规则类型标签。前端只保留已实现能力的编码校验，字典不授予新协议能力。

V015 已在本机独立 MySQL 的 panoragate 库事务执行，新增 15 类、86 项。执行前备份受影响字典；回读与真实接口一致。第二次执行新增 0 项；在事务保存点内模拟标签、排序、状态修改并验证重跑保留，随后回滚模拟修改并提交正式种子。未修改现有业务规则、授权或凭据。仅清理 Redis 15 中本次 15 个字典缓存键，未清空其他缓存或重启用户服务。

16 项 Node 规则序列化与字典测试通过；前端生产构建通过。隔离 Chrome 36 项检查通过，覆盖八类表单、分页、响应布局与字典标签/排序、停用值保留、自定义模板、空字典、未知能力过滤、错误重试。页面异常与组件解析警告均为 0。真实后端字典读取、管理接口与测试会话退出合计 18 项通过；真实接口验收只有查询、登录和退出。后台字典写服务复用原实现，本批没有修改 Java，沿用现有 JAR。

日志和截图位于迁移工作区 `.local/scratch/panoragate-rule-dictionaries/`：`ui-build.log`、`browser-check.log`、`browser-validation.json`、`live-validation.json` 和 `dictionary-rule-form.png`。代码与数据库备份位置分别记录在 `backup-path.txt` 与 `database-backup-path.txt`。前端源码、测试、生产 dist 与 SQL 已交付，刷新前端使用。维护说明见 RULE-DICTIONARIES.md。

## 资产系统类型字典，2026-11-24

资产系统类型由自由文本输入改为 `fortress_system_type` 字典下拉选择，初始提供 Linux（linux）、Windows（windows）。列表使用字典标签，支持已知历史大小写及 win / liunx 写法的显示匹配；编辑保持原值，停用或未知旧值不会因保存其他字段而被清空。新选择必须来自已启用字典项；字段保持可选。

V016 已在独立 MySQL panoragate 库事务执行，新增一类两项。执行前备份受影响字典；验证重跑不新增重复项，自定义标签/排序/状态保留，已有资产系统类型没有更新。真实字典读取、后台管理列表、资产读取及测试会话退出 5 项通过，只清理 Redis 15 中的 sys_dict:fortress_system_type 缓存键，未修改业务资产。

4 项 Node 系统类型测试通过，前端生产构建通过。隔离 Chrome 对生产构建完成 7 项检查，覆盖标准键值提交、旧 win 和未知值保存、标签/排序刷新、停用项保留、空字典无回退及加载失败重试；页面异常和组件解析警告均为 0，所有保存均为测试夹具。Java 与服务 JAR 沿用原版本，本批未启停用户服务。

迁移工作区 `.local/scratch/panoragate-system-type-dictionary/` 保存 `ui-build.log`、`browser-check.log`、`browser-validation.json`、`live-validation.json`、`system-type-form.png`，以及记录代码/数据库备份位置的 `backup-path.txt` 和 `database-backup-path.txt`。前端源码、dist、V016 和维护说明 ASSET-DICTIONARIES.md 已交付。

## 角色配置弹窗自适应高度（2026-11-24）

“成员与授权”从固定近满屏高度改为随当前标签页内容收缩，最大宽度由 1080px 调整为 960px。角色成员、资源授权、规则组三个标签展示总数，分别默认每页 10 条；表格自然高度最多容纳 10 行，更大分页在表格内滚动，分页紧跟表格，移除重复分隔线。空表格使用紧凑占位，窄屏和低高度屏幕保留内部滚动与关闭按钮。

隔离 Chrome 对生产构建完成 10 项检查：单条、空列表、1280×720 完整显示 10 行、25 条数据三页、20 条分页内部滚动、添加授权子弹窗、390×844、1110×500 及只读权限均通过。单条成员弹窗实测 960×329px，10 条数据时约 960×635px；页面异常、组件解析警告和真实业务写入均为 0。前端生产构建通过，本批只更新角色页面与 dist，沿用现有后端与数据库。

验收记录、尺寸和截图位于迁移工作区 `.local/scratch/panoragate-role-modal-density/`，包括 `browser-validation.json`、`browser-check.log`、`ui-build.log`、`single-member.png`、`ten-members.png` 和 `mobile-member.png`。原角色页面备份路径记录在同目录 `backup-path.txt`。

## VNC 局部位图与异步录像写入（2026-12-08）

VNC 保留原 SMVA 文件格式和 RFB 帧确认，录像源改为先通过有界队列入场，独立写线程聚合顺序写入、定期刷盘，断开后排空并强制封存 `session.smvj`。实时通道不再逐帧或逐次输入 fsync；异常退出只恢复完整帧前缀，历史 `session.smvj` 兼容。浏览器复用 OffscreenCanvas / 局部位图回退和独立光标层。

Windows JDK 21 下执行 32 项 VNC 与原生审计测试以及 33 项 RDP、桌面存储和会话回归测试，全部通过。受本机沙箱临时目录清理限制，JUnit 临时文件放在 `target/vnc-audit-tests-tmp` 并保留。回环测试阻塞审计写线程，验证未落盘时画面、ACK 和键鼠仍可推进，恢复后封存文件同实时记录逐字节一致；另覆盖队列/源限额、写入故障关闭会话、旧路径及 `.part` 前缀恢复、重启后完整文件封存和 MP4 验证。

前端 20 项桌面单测通过。Chrome 回归通过 VNC 局部位图、OffscreenCanvas、转移失败回退、独立光标、尺寸变化与 ACK，RDP 实时渲染以及 RDP/VNC MP4 与旧 SMRR 回放。后端 JAR 和前端 dist 已重新构建；最终 JAR 的 RDP/VNC 审计子进程 ABI 2 自检通过。未启停用户服务，未连接真实业务 VNC 目标，也未执行长时间或多会话性能压测。

## 网页桌面视口与 VNC 授权账号（2026-12-09）

复现宽屏条件下画布宽约 925px、键鼠容器宽 1900px 的错位。修复后按可用宽高等比居中，画布、光标、水印与键鼠边界一致，点击留白不提交操作。Chrome 和 Edge 回归覆盖 1920×1200 VNC 画面、窄窗口变化、缩放后的点击坐标、OffscreenCanvas / 局部位图回退；Chrome 的 RDP GFX 浏览器回归通过。

生产构建的 Edge 测试从「我的资产」进入 VNC 新标签页，验证有单一授权账号 `root` 时默认选中、已托管密码时无输入框、票据只携带账号 ID，连接工具栏显示后端授权账号；未保存密码时只要求本次 VNC 服务密码。87 项前端单测、54 项后端相关测试及前后端生产构建通过。没有修改授权记录或重启运行中的服务；未访问截图中的实际目标。

## VNC 断开、目标 TCP 与重连（2026-12-09）

按用户反馈的入口、IP 与会话审计只读核对：多次正常断开均有不同会话编号，状态为 CLOSED/CLIENT_CLOSED；复查时该入口无 ACTIVE/CONNECTING 记录，本机无到该目标的 TCP 连接。录像已归档不表示目标仍在线。真实目标未主动拨号，也未重启服务。

增加服务端显式关闭、WebSocket 关闭回调、传输异常及关闭回调缺失时的本地巡检回归。回环 VNC 用真实 TCP 验证断开后目标收到 EOF、同端口第二次连接重新认证，以及拨号前取消不接触目标。浏览器生产构建测试经本地真实 WebSocket 握手验证关闭消息、旧画面移除、新票据和新会话；Chrome/Edge 通过。Java 定向回归 63 项、Node 88 项、RDP/VNC 画面与 MP4 回放测试及前后端构建通过。

## 2026-12-10 Docker 密钥初始化与离线轮换

- 源码 `application*.yml` 改为外部配置引用；原有本机配置无损移出资源目录，保存在被 Git/Docker 构建排除的 ACL 受限外部目录。没有读取或修改真实本机数据库。新构建的 JAR 中两个 YAML 的密码与密钥字段均无字面值。
- JDK 21 Maven 定向测试并打包成功：`FortressCoreIntegrationTest` 28 项，server 27 项（密钥初始化/元数据/轮换/锁/ConfigTree/Compose 合约 16 项、管理员初始化 8 项、平台组装定向回归 3 项），合计 55 项通过。整套 `ApplicationAssemblyTest` 中另有 7 项提示符等待/共享测试数据失败，与改造前 `target/terminal-multiprotocol-baseline-test.log` 中同名失败一致；本批未修改 SSH 传输实现，不宣称全量测试通过。
- WSL Linux Docker Compose 2.40.3 的普通及维护 profile 配置检查、`sh -n` 通过。`deploy/tests/docker_key_smoke.py --docker` 使用新建的唯一测试项目和合成密钥，验证打包 JAR 的 POSIX 0700/0600 与 UID/GID、首次初始化幂等、密钥目录丢失拒绝再生成、跨进程共享/独占锁、Token 文件手动轮换，及本机缓存的 MySQL 8.0 / Redis 7.0 容器健康检查、SQL V001-V030、真实 MySQL 账号 DEK 手动重包裹、旧 key ID 拒绝与新主密钥解密。测试项目及临时目录在成功后清理。未拉取镜像，不连接已有部署；默认 MySQL 8.4 / Redis 7.4 以及完整后端、前端 Docker 镜像构建和真实目标协议仍需验收。
