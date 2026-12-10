# SSH 网页运维

开源版提供 SSH 网页终端，不提供原生客户端连接选项。目标支持托管密码认证，以及按资源授权手动输入密码。目标 SSH 私钥与证书、SFTP/文件传输尚未提供。SSH 运行在同一个 Spring Boot 服务，协议模块依赖 SPI，不依赖 core。

## 升级与配置

已运行第三批 PanoraGate 数据库的环境，停止写入并备份后，只追加 V006__ssh_native_entry.sql 一次；第二批需依次追加 V004 至 V006。新库执行 V001 至 V006。应用不自动执行 SQL。旧 smart-monitoring 数据库不能直接套用。

- PANORAGATE_WEB_ORIGINS：实际网页 Origin，逗号分隔，如 https://gate.example.com。必须包含协议、主机及非默认端口，不带路径或末尾斜杠；不允许星号。开发默认 localhost/127.0.0.1 的 5173 和 8088。
- PANORAGATE_SSH_RECORDING_PATH：受保护的本地持久目录，默认 ./recordings/ssh。必须在 ruoyi.profile、nginx 静态根及其他文件服务根目录外；禁止共享给无权限人员。启动服务账号需要写入和同步权限，Windows 上配置目录 NTFS ACL；类 Unix 文件夹 0700、录像 0600。
- PANORAGATE_SSH_RECORDING_MAX_BYTES：单会话录像上限，默认 100 MiB；达到上限即断开。网页播放器支持 20 MiB / 20 万帧，较大文件可认证下载至本地播放。
- 前端代理必须支持 WebSocket Upgrade。随附 Vite 与 nginx 示例已配置，生产站点使用 HTTPS/WSS。反向代理须保持 Origin 和 Sec-WebSocket-Protocol，不要记录该请求头；URL 不携带票据或 JWT。客户端 IP 默认使用服务端 remoteAddr，代理环境见架构文档。

## 首次使用

1. 在“资产管理 / 编辑 / 主机信息”创建 SSH 入口，在“账号配置 / SSH”填写目标账号和密码，并分配完整堡垒机资源授权。
2. 当前版本默认跳过目标服务器主机指纹校验，不需要登记 SSH 主机 SHA256 指纹即可连接。`PUT /fortress/ssh/endpoints/{id}/host-keys` 接口仍保留用于兼容旧数据，但登记记录不参与连接准入。
3. 设置命令模式、规则、时区、允许日期、星期及同日时间段。跨夜时段应拆为未来扩展，目前不支持；结束分钟包含在允许范围内。修改策略会在下一次校验时终止已有会话。
4. 用户在「我的资产」点击「连接资产」，选择 SSH 和登录方式，再点击「网页连接」。手动登录需要单独授权；选择未保存密码的托管账号时，只能输入本次连接的密码，不能修改账号。已保存的托管密码只由服务端使用，不返回网页。启用登录前审批时先点击「申请登录」，批准后在「我的登录申请」使用该审批。
5. 在“SSH 会话”查看会话、命令及输出、录像偏移与回放，在线会话可关闭。普通用户仅能查看/关闭自己的会话；查看全部审计与关闭其他会话分别需要独立权限。审计页手动刷新可查询在线命令与状态。

## 授权、审批和安全行为

平台 Token 验证后通过 HTTP 签发 30 秒一次性随机票据，服务器只保存票据哈希；票据绑定当前登录态、用户、Origin、网络对端及目标账号。WebSocket 在 Sec-WebSocket-Protocol 请求头携带 ticket.票据，并只协商 panoragate 子协议。票据不进入 URL、浏览器持久存储或操作日志。连接前检查当前 Redis 登录态及数据库授权，凭据只在服务器解密后用于 SSH 认证。

同一用户最多 2 个待连接票据、网页和原生合计 5 个连接中/在线会话，单机合计最多 100 个。输入前与每 2 秒校验 Redis 登录态、用户/角色/资产/IP/入口状态、完整资源授权、账号、策略版本与时段，撤销或登出后关闭。重新登录不自动恢复原会话。非交互的网络超时与写入积压也会关闭连接。

登录审批是创建后 10 分钟内有效的一次性申请，审批人不能是申请人。批准绑定用户、入口、IP、账号和策略版本，网页在 WebSocket 握手中、原生在 shell 开始时原子消费，之后连接失败也不会恢复批准，需要重新申请。策略变化需重新申请。独立规则管理支持敏感命令审批：命中规则时命令先挂起并创建审批单，审核人批准后重新提交同一命令，SSH 会原子消费单次批准；审核人资格、目标授权、规则版本和有效期任一变化都会拒绝继续执行。

目标服务器主机指纹校验已关闭；只开启密码认证与 PTY shell，不开放目标 exec、SFTP、端口转发或 Agent 转发接口。请仅在受信任的开发或内网环境使用此模式。

## 命令审计和限制

网页和原生 SSH 默认使用 `shadow`。Bash 审计钩子确认命令边界和退出码，VT 只旁路比对；非 Bash 和设备 CLI 使用参考项目已有的终端回显检查。Bash 下回车前检查可确认的输入行并写入 `ATTEMPT`，保存失败或未获许可不释放回车。Tab 补全和历史调出时不猜测命令；没有适用的入口、全局或角色命令规则时，正常提交，由 Bash 钩子报告完整命令。有命令规则时，不能以执行级黑名单熔断替代提交前的白名单和审批。

审计会话不使用 `HISTCONTROL` 的重复过滤选项，保留 `ignorespace`，不改启动文件或 `HISTIGNORE`。同一条命令的多次提交应分别记录；只使用已持久化的尝试编号关联后续事件，未关联的终端事件不占用命令编号。

命令审计默认按尝试编号分页，每次提交显示一行，输出按事件顺序合并，回放从提交偏移开始。回显按已确认的命令文本展示，不把包含退格的原始回显当作命令或输出。切换「原始事件」可查看原记录及未归属的终端内容；合并预览较长时会标记截断。

黑名单为区分大小写的字面“包含”规则，白名单为去除首尾空格后的整行精确匹配，均非正则。空黑名单允许所有命令，空白名单拒绝所有非空命令。

没有适用的命令规则时，`shadow` 不阻断 Bash 返回提示符前的交互输入，不把这些输入猜作独立命令；没有 Bash 钩子上报的嵌套 Shell 内部输入只有终端录像，不能承诺逐条审计。非 Bash 的 VT 回显检查仍按主提示符与 `>` 续行区分命令，无法识别时拒绝提交。

嵌套终端不会建立独立资产授权；需要独立审计的二跳目标应作为资产直接连接。

终端规则不提供 shell 语义沙箱，不能保证覆盖脚本内部、编辑器/TUI、编码/别名或远端子程序内部的每条命令；目标账号仍应具有适当权限。已允许的编辑器等交互程序按屏幕证据审计。隐藏密码输入不进入按键录像或命令缓冲；若目标主动回显密码，或用户在普通命令参数中写入秘密，目标输出与确认命令仍会包含这些内容。

RESULT 使用 UNKNOWN 表示终端回到提示符等推断，不能将其解释为成功退出码。原始目标输出与 resize 先写 cast 并同步磁盘，再发送客户端；录像不记录原始输入按键。命令与输出审计写入失败、录像不可写或超过大小上限会关闭会话。进程重启会把未结束会话标记 FAILED/SERVER_RESTART、录像标记 INTERRUPTED；中断录像可能没有完整尾帧。

## 数据、备份与验证边界

pg_ssh_* 表保存主机信任、策略、审批、会话和命令，历史会话/审计不随资产删除而删除。录像名由服务端 UUID 生成，下载校验归属或审计权限，拒绝路径穿越和链接目录。录像现有单文件与总量限额、磁盘空闲保护、服务日志预警和默认关闭的保留期清理；已过期录像不可回放，会话及命令审计继续保留。离线备份/校验/隔离恢复方法见 STORAGE.md。MySQL 审计表清理与对象归档尚未实现；本地同步写入优先保证审计约束，正式发布前需测量目标磁盘下的并发吞吐。

备份包含数据库、受保护录像目录、同一主密钥、原生入口固定主机密钥和部署配置。不要直接替换已有凭据主密钥；轮换/旧密文迁移仍待建设。本次用临时本机 SSH 服务、合成 shell、隔离 H2 和 Redis 测试替身验证，不连接任何现有目标或数据库。真实 MySQL/Redis、真实目标 shell、浏览器端终端和回放仍需部署验收，见 VALIDATION.md。

## 原生入口实现参考（非开源版使用指南）

以下为保留的服务端实现说明。开源版「我的资产」不提供凭据签发弹窗，请使用网页终端。

原生监听默认不启动，不生成密钥文件。管理员先在受保护目录生成一次固定 OpenSSH 主机密钥，保留并备份私钥及公钥。支持 ECDSA 至少 256 位或 RSA 至少 3072 位；本批加载无口令的私钥，由文件权限及服务账户隔离保护。密钥路径必须位于平台文件根和静态站点目录之外，路径不得包含符号链接或 Windows junction。密钥缺失、损坏、格式不支持、可被其他普通用户读取时启动失败。文件内容不会自动替换。

类 Unix 首次生成示例（确认目标文件不存在，再执行；设置空密钥口令）：

~~~sh
umask 077
mkdir -p keys
ssh-keygen -t ecdsa -b 256 -N '' -f keys/ssh_host_ecdsa_key
chmod 700 keys
chmod 600 keys/ssh_host_ecdsa_key
ssh-keygen -lf keys/ssh_host_ecdsa_key.pub -E sha256
~~~

Windows 在服务账户下首次生成，执行 ssh-keygen 时交互输入空口令两次：

~~~powershell
New-Item -ItemType Directory -Path .\keys
ssh-keygen -t ecdsa -b 256 -f .\keys\ssh_host_ecdsa_key
$taskKey = (Resolve-Path .\keys\ssh_host_ecdsa_key).Path
$taskOwner = [Security.Principal.WindowsIdentity]::GetCurrent().User
$taskAcl = [Security.AccessControl.FileSecurity]::new()
$taskAcl.SetOwner($taskOwner)
$taskAcl.SetAccessRuleProtection($true, $false)
$taskRule = [Security.AccessControl.FileSystemAccessRule]::new($taskOwner, 'Read', 'Allow')
$taskAcl.AddAccessRule($taskRule)
Set-Acl -LiteralPath $taskKey -AclObject $taskAcl
ssh-keygen -lf .\keys\ssh_host_ecdsa_key.pub -E sha256
~~~

Windows 校验只允许文件所有者、SYSTEM 和 Administrators 的读取或修改授权；使用中文/域账户环境时，以实际账户及 ACL 为准。保护父目录，禁止普通用户替换密钥。若服务使用另一个账户，应将所有者和读取规则配置为该服务账户。

| 环境变量 | 含义与默认值 |
|---|---|
| PANORAGATE_SSH_NATIVE_ENABLED | false；显式设为 true 才启动 |
| PANORAGATE_SSH_NATIVE_BIND_HOST | 127.0.0.1；按部署网络设置实际监听地址 |
| PANORAGATE_SSH_NATIVE_PORT | 2222，本机 TCP 监听端口 |
| PANORAGATE_SSH_NATIVE_HOST | 必填，对客户端可达的 DNS 名或 IP，不包含协议和路径 |
| PANORAGATE_SSH_NATIVE_PUBLIC_PORT | 2222，客户端使用的 TCP 端口 |
| PANORAGATE_SSH_NATIVE_HOST_KEY | ./keys/ssh_host_ecdsa_key，固定私钥文件 |

改配置后重启主服务。直接对外监听时，按实际网络访问范围配置地址与端口；经 TCP 代理部署时，代理透传 SSH 字节流，不启用 proxy_protocol 头。本批审计记录 TCP 对端地址，经代理时即代理 IP；未迁入旧系统的原生 PROXY 解析或 Redis 共享主机密钥方案。

## 原生凭据与会话限制（服务端实现参考）

一次性原生凭证与浏览器 WebSocket 票据使用不同的随机值和内存哈希表，不能互换。凭证不绑定 HTTP 和 TCP 同一来源 IP，以适应两条接入路径；必须保护这个 60 秒内有效的承载式秘密，目标密码不返回客户端。原生监听只接受 password 方法下的固定 panoragate 用户；不接受密码修改、交互认证、客户端环境透传、exec/scp、SFTP、端口/Agent/X11 转发。每条认证 TCP 连接最多一个 session 通道和一个 PTY shell；额外通道不能重新消费原认证。客户端所选 TERM 不透传至目标，目标统一使用 xterm-256color。

原生监听最多保留 128 条 TCP 连接（含未认证连接），认证超时 20 秒，未开 shell 空闲 60 秒，已开 shell 的 SSH 传输空闲 30 分钟；持续授权检查仍每 2 秒执行。输出窗口等待超过 5 秒会关闭相应连接。客户端暂停输入不会被该 5 秒背压超时误断。限额与超时是单进程保护，正式部署仍需测量容量。
