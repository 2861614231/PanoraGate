# PanoraGate UI

在 `panoragate-ui/` 下操作，使用 Node.js 20.19+ 或 22.12+ 和 npm。后端、数据初始化和登录配置见[本地开发指南](../docs/DEVELOPMENT.md)。

```powershell
npm ci
npm run dev
```

开发地址 `http://127.0.0.1:5173`。[Vite](vite.config.js) 将 `/dev-api` 代理到 `http://localhost:8080`，支持 WebSocket。变更端口时同步检查后端 `PANORAGATE_WEB_ORIGINS`。不要将后端密码、令牌密钥或主密钥写入 `VITE_*`。

## 检查与构建

PowerShell 下显式展开测试文件，排除需要独立浏览器的脚本：

```powershell
$tests = Get-ChildItem tests/*.test.mjs, tests/fortress/*.spec.mjs
node --test $tests.FullName
npm run build:prod
```

在 Bash 下使用 `node --test tests/*.test.mjs tests/fortress/*.spec.mjs`。生产构建输出 `dist/`，`npm run preview` 用于本地预览。当前 [package.json](package.json) 未定义 `npm test`。

[浏览器测试](tests/fortress/)中的 `*.browser.mjs` 单独运行。例如 `node tests/fortress/rdp-viewer.browser.mjs` 需要可解析的 Playwright 和本机 Chrome，可通过 `VT_NODE_MODULES` 指定额外模块目录，`VT_BROWSER_CHANNEL` 选择浏览器通道。模拟网络不能代替目标联调。

页面结构、权限路由与列表回归见[界面规范](../docs/UI-STYLE.md)。
