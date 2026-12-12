# 前端界面与列表规范

前端采用 Vue 3、Element Plus 及项目已有组件。以下路径以 [panoragate-ui](../panoragate-ui/) 为基准，启动和检查命令见 [UI README](../panoragate-ui/README.md)。

## 布局与组件

- 公共页面使用 `.pg-page`、`.pg-page-body`。保留面包屑、筛选、输入提示、确认和错误信息，不重复堆叠栏目名、标题及说明横幅。
- 优先使用[全局主题](../panoragate-ui/src/assets/styles/panoragate.scss)的 `--pg-*` 变量和共享 [ProtocolBadge](../panoragate-ui/src/components/ProtocolBadge/index.vue)。浅色、暗色都要检查文字和状态对比度。
- 主列表复用 [ListTable](../panoragate-ui/src/views/fortress/components/ListTable.vue) 和 [ListPagination](../panoragate-ui/src/views/fortress/components/ListPagination.vue)，按筛选区和分页的实际高度分配剩余空间。表格内部滚动，分页和主要操作保持可见。矮屏优先压缩留白，不继续缩小文字。
- 资源授权使用角色目录和「用户授权 / 资产授权 / 规则授权」三个标签。切换角色后不得展示上个角色的授权数据。文件权限与桌面权限分别编辑，见[授权规则](ACCESS.md#资源授权)。
- 业务数据来自真实接口。演示与回归数据放在测试夹具中，不在生产页面内置样例资产或假工单。

## 分页与权限

登录审批、命令审批和会话审计使用服务端分页，先过滤当前用户有权查看的记录，再计算总数。共享分页组件支持每页 10、20、50 或 100 条。统一列表不等于跨协议授权。使用本地分页的列表在筛选后回到第一页；删除最后一条时校正页码。空状态、加载中和请求失败分别呈现，不能用空列表掩盖加载失败。

菜单以服务端返回的路由为准，首页快捷入口只展示已授权页面。旧平铺路径由 [menuNavigation.mjs](../panoragate-ui/src/utils/menuNavigation.mjs) 按实际授权生成隐藏跳转，保留查询参数和页内锚点。旧地址与目录重合时合并重定向，不注册重复路径；测试见 [menuNavigation.test.mjs](../panoragate-ui/tests/menuNavigation.test.mjs)。前端隐藏按钮不代替服务端鉴权。

## 浏览器回归

| 场景 | 检查重点 |
|---|---|
| 1280 × 720、1366 × 768 | 常规单行列表以至少 10 条与分页同时可见为目标；折叠侧栏、切换页签后重新计算高度 |
| 390 × 844、低高度窗口 | 表单可滚动，主操作和关闭按钮可达；长主机名、账号和路径不遮挡操作 |
| 只读角色、空数据、翻页 | 未授权菜单和写操作不可用，切换协议或搜索后页码与结果一致 |
| 终端与桌面 | 切换会话、缩放、全屏、失焦与断开后检查键鼠释放、文件任务状态和最后一帧清理 |

## 界面示例

截图使用示例数据，仅说明页面布局；工作台、审批与审计见[项目首页](../README.md#产品预览)。

![规则管理](images/ui-rules.png)

<details>
<summary>登录与紧凑列表参考</summary>

![登录页](images/ui-login.png)

![资产列表布局](images/ui-compact-targets.png)

![审批列表布局](images/ui-compact-approvals.png)

</details>
