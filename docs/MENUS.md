# 运维菜单分组

V012 将原“堡垒机”下的五组提升为一级目录，按功能模块组织现有页面。侧栏直接展示下列五组，不再保留“堡垒机”外层：

| 一级目录 | 页面 |
|---|---|
| 运维工作台 | 我的资产 |
| 资源管理 | 资产管理、资源授权 |
| 账号管理 | 托管账号 |
| 审批中心 | SSH登录审批、数据库登录审批、桌面登录审批、命令审批 |
| 运维审计 | SSH会话、数据库会话、桌面会话 |

RDP/VNC 继续作为社区功能，由“我的资产”进入桌面连接，在审批中心与运维审计中分别处理登录审批和会话。此调整不新增协议或审批能力。

## 升级

已执行 V011 后，备份 `sys_menu` 和 `sys_role_menu`，核对 3040～3044 为原有五组、3000 下没有其他自定义子菜单。在暂停菜单及角色授权编辑时，以一个数据库事务执行 `sql/V012__fortress_top_level_menus.sql` 一次，失败时回滚。同步本批前端源码与生产产物，刷新页面或重新登录；后端业务代码未变，可保留原后端 JAR。V010 环境先按旧升级说明执行 V011；新空库从 V001 顺序执行至 V012。

既有页面、按钮 ID、组件、路由名及权限字符串保留。V011 只为已拥有相应子页面的角色补必要目录；V012 不增删角色关联，将五组变为顶层 Layout 路由，停用空的旧外层 3000，并把系统管理、系统监控保留在五组之后。只拥有旧外层或按钮权限的角色不会自动取得子页面或新目录。堡垒机资源角色、成员、凭据与资源授权不变。以后在“系统管理 / 角色管理”分配页面时，应同时选中它所属的目录。

## 路由兼容

| 原地址 | 新地址 |
|---|---|
| /fortress/targets | /fortress/workbench/targets |
| /fortress/assets | /fortress/resources/assets |
| /fortress/roles | /fortress/resources/roles |
| /fortress/accounts | /fortress/credentials/accounts |
| /fortress/approvals | /fortress/approvals/ssh |
| /fortress/database-approvals | /fortress/approvals/database |
| /fortress/desktop-approvals | /fortress/approvals/desktop |
| /fortress/sessions | /fortress/audit/ssh |
| /fortress/database-sessions | /fortress/audit/database |
| /fortress/desktop-sessions | /fortress/audit/desktop |

上表是原平铺地址到 V011 地址的兼容关系；V012 保留全部 V011 页面地址，只改变原生菜单层级。旧书签按当前用户获得的菜单生成隐藏重定向，保留查询参数和页内位置；无对应页面授权则不生成旧入口。旧 `/fortress/approvals` 与新审批中心目录同路径，兼容跳转合并到实际路由，保留 Layout / 子页面 / 路由名，避免注册重复路径；没有 SSH 审批页面权限时不生成该 SSH 跳转。后台业务 API 地址不变。面包屑现在显示“首页 / 一级目录 / 页面”，支持含连字符的页面路径。

## 规则拦截的当前范围

现有 SSH 和数据库入口已具备命令黑白名单拦截，配置在“资源管理 / 资产管理 / IP 与入口 / SSH 策略或数据库策略”。黑名单按包含匹配，白名单按整行精确匹配；SSH 编辑器/脚本内部操作、SQL 注释或存储过程中的操作不能通过文本规则全面识别。

规则管理已挂到“资源管理”，提供规则组、规则项、全局规则和角色规则组绑定；命令审批已挂到“审批中心”，提供敏感命令审批单的审核和申请人查询。V013 只新增菜单与业务表，不改变既有资产、账号和登录审批页面地址。

规则执行采用黑名单优先、白名单未命中拒绝、规则异常拒绝的策略。命令审批单保存审核人快照，但审核和消费时会再次检查审核人状态、申请人的资产授权、规则版本、审批有效期和目标账号快照。
