import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import http from 'node:http'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { recordCrc } from '../../src/utils/vncFrameDecoder.js'

// Run against a production UI build. No credentials or live endpoint connections are used.
const dist = path.resolve(process.env.VT_UI_DIST || fileURLToPath(new URL('../../dist', import.meta.url)))
const requireRuntime = createRequire(process.env.VT_NODE_MODULES ? path.join(process.env.VT_NODE_MODULES, 'package.json') : import.meta.url)
const { chromium } = requireRuntime('playwright')
const index = await fs.readFile(path.join(dist, 'index.html'))
const mime = { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml' }
const server = http.createServer(async (req, res) => {
  const pathname = new URL(req.url, 'http://localhost').pathname, ext = path.extname(pathname)
  if (!ext) { res.setHeader('Content-Type', 'text/html'); res.end(index); return }
  const file = path.resolve(dist, '.' + pathname)
  if (!file.startsWith(dist + path.sep)) { res.writeHead(404).end(); return }
  try { const body = await fs.readFile(file); res.setHeader('Content-Type', mime[ext] || 'application/octet-stream'); res.end(body) }
  catch { res.writeHead(404).end() }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))

const base = `http://127.0.0.1:${server.address().port}`
const ports = { ssh: 22, mysql: 3306, postgresql: 5432, redis: 6379, rdp: 3389, vnc: 5900, plugin: 1234 }
const rows = Object.entries(ports).map(([protocol, port]) => ({ protocol, port, fortressAssetId: `asset-${protocol}`,
  fortressEndpointId: `entry-${protocol}`, fortressAssetIpId: `ip-${protocol}`, assetName: `Fixture ${protocol}`,
  ipAddress: protocol === 'vnc' ? '192.0.2.250' : '192.0.2.10', assetGroupId: protocol === 'vnc' ? 'desktops' : 'lab', loginApprovalRequired: protocol === 'vnc' }))
const hostGroups = [{ id: 'desktops', groupName: 'VNC 专用组' }, { id: 'lab', groupName: '其他入口' }, { id: 'empty', groupName: '无授权组' }]
const account = { id: 'fixture-account', account: 'operator', passwordConfigured: true }
const menu = { path: '/fortress/workbench/targets', name: 'FortressTargets', component: 'fortress/targets/index', meta: { title: '我的资产' } }
const vncTarget = { endpointId: 'entry-vnc', ipId: 'ip-vnc' }
const now = Date.now(), pass = { id: 'pass-vnc', accountId: account.id, accountName: account.account, effectiveStatus: 'APPROVED',
  usageMode: 'window', windowStart: new Date(now - 60000).toISOString(), windowEnd: new Date(now + 60000).toISOString() }

function vncPacket(type, sequence, payload = Buffer.alloc(0)) {
  const bytes = Buffer.alloc(32 + payload.length)
  bytes.writeUInt32BE(0x534d5641); bytes[4] = 1; bytes[5] = type
  bytes.writeBigUInt64BE(BigInt(sequence), 8); bytes.writeUInt32BE(payload.length, 24); payload.copy(bytes, 32)
  bytes.writeUInt32BE(recordCrc(bytes), 28)
  return bytes
}

let browser
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  const context = await browser.newContext({ viewport: { width: 1500, height: 850 } })
  await context.addCookies([{ name: 'PanoraGate-Token', value: 'fixture-token', url: base }])
  const calls = [], errors = [], desktopInput = []
  let pasted
  const pasteReceived = new Promise(resolve => { pasted = resolve })
  let favorite = false, approvalStatus = 'PENDING'
  await context.route('**/prod-api/**', async route => {
    const request = route.request(), url = new URL(request.url()), name = url.pathname.slice('/prod-api'.length)
    const method = request.method(), data = name.endsWith('/upload') ? request.postDataBuffer() : request.postDataJSON()
    calls.push({ method, name, data, endpoint: url.searchParams.get('endpointId') })
    let result
    switch (name) {
      case '/getInfo': result = { user: { userId: 2, userName: 'fixture' }, roles: ['operator'], permissions: ['fortress:target:list'] }; break
      case '/getRouters': result = { data: [menu] }; break
      case '/fortress/my/targets': result = { data: rows, hostGroups }; break
      case '/fortress/my/accounts': result = { data: [account] }; break
      case '/fortress/my/login-approval-required': result = { data: url.searchParams.get('endpointId') === 'entry-vnc' }; break
      case '/fortress/lists/approvals': result = { data: { items: [pass] } }; break
      case '/fortress/ssh/workspace/preferences': result = { data: {} }; break
      case '/fortress/ssh/workspace/snippets': result = { data: [] }; break
      case '/fortress/ssh/workspace/favorites': result = { data: favorite ? [vncTarget] : [] }; break
      case '/fortress/ssh/workspace/favorites/entry-vnc/ip-vnc': favorite = method === 'PUT'; break
      case '/fortress/ssh/workspace/recent': result = { data: [{ ...vncTarget, connectedAt: new Date(now).toISOString() }] }; break
      case '/fortress/ssh/sessions/fixture-ssh/sftp/capabilities':
        result = { data: { verified: true, maxBytes: 1048576, policies: [{ id: 7, root: '/data', actions: ['LIST', 'UPLOAD', 'DOWNLOAD', 'MKDIR'] }] } }; break
      case '/fortress/ssh/sessions/fixture-ssh/sftp/actions':
        result = { data: data.path === '/data' ? [{ name: 'logs', type: 'DIRECTORY' }, { name: '.hidden', type: 'FILE', size: 0 }] : [] }; break
      case '/fortress/ssh/sessions/fixture-ssh/sftp/transfers': result = { data: { id: 'upload-ticket', size: data.size } }; break
      case '/fortress/ssh/sessions/fixture-ssh/sftp/transfers/upload-ticket/upload': result = { data: true }; break
      case '/fortress/ssh/tickets': result = { data: { ticket: 'fixture-ssh-ticket' } }; break
      case '/fortress/desktop/tickets': result = { data: { ticket: 'fixture-desktop-ticket' } }; break
      case '/fortress/database/sessions': result = { data: { id: `fixture-${data.protocol}`, protocol: data.protocol } }; break
      case '/fortress/database/sessions/fixture-mysql/commands':
      case '/fortress/database/sessions/fixture-postgresql/commands': {
        if (data.command === 'SELECT blocked;') return route.fulfill({ status: 403, json: { code: 403, msg: '测试策略拒绝' } })
        if (data.command === 'SELECT reviewed;' && !data.approvalId) result = { data: { id: 'fixture-review', status: approvalStatus } }
        else result = { data: { columns: ['值', 'nullable'], rows: [['Fixture-查询', null]], affectedRows: -1, truncated: false } }
        break
      }
      case '/fortress/database/sessions/fixture-redis/commands':
        if (data.command === 'ECHO closed') return route.fulfill({ status: 410, json: { code: 410, msg: '数据库会话已结束，请重新连接' } })
        result = { data: { columns: ['结果'], rows: [['PONG']], affectedRows: -1, truncated: false } }; break
    }
    await route.fulfill({ json: { code: 200, ...result } })
  })
  await context.routeWebSocket('**/prod-api/fortress/ssh/ws', socket => {
    socket.send(JSON.stringify({ type: 'ready', sessionId: 'fixture-ssh' }))
  })
  await context.routeWebSocket('**/prod-api/fortress/desktop/ws', socket => {
    const size = Buffer.alloc(8); size.writeUInt32BE(1920); size.writeUInt32BE(1200, 4)
    const rect = Buffer.alloc(20); rect.writeUInt16BE(1920, 4); rect.writeUInt16BE(1200, 6); rect.writeInt32BE(2, 8)
    socket.onMessage(raw => {
      const m = JSON.parse(raw)
      desktopInput.push(m)
      if (m.type === 'clipboard' && m.text === 'keyboard paste') pasted()
      if (m.type === 'key' && m.code === 'KeyC' && m.action === 'down') socket.send(JSON.stringify({ type: 'clipboard', text: 'copy from desktop' }))
      if (m.type === 'clipboard') socket.send(JSON.stringify({ type: 'clipboard', text: '远程文本' }))
    })
    socket.send(JSON.stringify({ type: 'ready', transport: 'rfb', sessionId: 'fixture-vnc', clipboardEnabled: true,
      clipboardUploadEnabled: true, clipboardDownloadEnabled: true, clipboardMaxChars: 16384 }))
    socket.send(vncPacket(1, 1, size)); socket.send(vncPacket(2, 2, rect)); socket.send(vncPacket(3, 3))
  })

  const page = await context.newPage()
  page.on('pageerror', error => errors.push(error.message))
  page.setDefaultTimeout(10000)
  await page.goto(`${base}/fortress/host-terminal`)
  const list = page.locator('.host-row:visible'), view = page.locator('.connection-heading')
  await list.first().waitFor()
  const rail = page.locator('.workspace-rail-left')
  const screenshot = rail.getByRole('button', { name: '截图', exact: true })
  const openSnippets = rail.getByRole('button', { name: '打开命令片段', exact: true })
  assert.equal(await page.locator('.workspace-body > .workspace-rail').count(), 1)
  assert.equal(await screenshot.isDisabled(), true)
  await openSnippets.click()
  const snippets = page.locator('.terminal-snippets')
  await snippets.getByText('没有匹配的命令片段', { exact: true }).waitFor()
  await page.locator('.arco-drawer').getByRole('button', { name: 'Close', exact: true }).click()
  await snippets.waitFor({ state: 'hidden' })
  assert.deepEqual(await list.locator('.arco-tag').allTextContents(), Object.keys(ports).map(protocol => protocol.toUpperCase()))
  assert.equal(await page.getByText('无授权组', { exact: false }).count(), 0)
  await page.locator('.group-label').filter({ hasText: 'VNC 专用组' }).click()
  assert.equal(await list.count(), 1)
  await list.getByRole('button', { name: '收藏资产' }).click()
  await list.getByRole('button', { name: '取消收藏' }).waitFor()
  await view.getByText('收藏', { exact: true }).click()
  assert.deepEqual(await list.locator('.arco-tag').allTextContents(), ['VNC'])

  const connect = async (protocol, label = '网页登录') => {
    await list.getByRole('button', { name: new RegExp(`Fixture ${protocol}\\b`) }).click()
    await page.getByRole('dialog', { name: '连接资产' }).getByRole('button', { name: label, exact: true }).click()
  }
  const topTabs = page.locator('.workspace-header .workspace-pages .arco-tabs-tab')
  const tab = label => topTabs.filter({ has: page.getByText(label, { exact: true }) })
  const closeTab = label => tab(label).locator('.arco-tabs-tab-close-btn').click()
  const newConnection = tab('新建连接'), vncLabel = '192.0.2.250 · VNC', mysqlLabel = '192.0.2.10 · MYSQL', sshLabel = '192.0.2.10 · SSH'
  const connectedDesktop = page.locator('.desktop-console').getByText('已连接', { exact: true })
  const connectedDatabase = page.getByText(/MYSQL 已连接/)
  await connect('vnc', '登录')
  await connectedDesktop.waitFor()
  const desktop = page.locator('.desktop-console:visible')
  await desktop.getByRole('button', { name: '剪贴板', exact: true }).click()
  await desktop.getByLabel('本机文本').fill('中文 text')
  await desktop.getByRole('button', { name: '粘贴到远程' }).click()
  await page.waitForFunction(() => document.querySelector('[aria-label="远程文本"]')?.value === '远程文本')
  assert.deepEqual(desktopInput.find(m => m.type === 'clipboard'), { type: 'clipboard', text: '中文 text', paste: true })
  await desktop.getByRole('button', { name: '收起交换面板' }).click()
  await context.grantPermissions(['clipboard-read', 'clipboard-write'], { origin: base })
  await page.evaluate(() => navigator.clipboard.writeText('keyboard paste'))
  await page.locator('.desktop-surface').focus()
  await page.keyboard.press('Control+v')
  await Promise.race([pasteReceived, page.waitForTimeout(5000).then(() => { throw new Error('No clipboard upload after Ctrl+V') })])
  assert.ok(desktopInput.some(m => m.type === 'clipboard' && m.text === 'keyboard paste' && m.paste))
  assert.equal(desktopInput.some(m => m.code === 'KeyV'), false)
  await page.keyboard.press('Control+c')
  await page.waitForFunction(async () => (await navigator.clipboard.readText()) === 'copy from desktop')
  assert.deepEqual(await topTabs.locator('.arco-tabs-tab-title').allTextContents(), ['新建连接', vncLabel])
  assert.equal(await page.locator('.workspace-main > .arco-tabs').count(), 0)
  assert.ok((await page.locator('.desktop-frame').boundingBox()).height > 300)
  assert.equal(await screenshot.isDisabled(), true)
  assert.equal(calls.find(call => call.name === '/fortress/desktop/tickets').data.approvalId, pass.id)
  await newConnection.click()
  await view.getByText('最近连接', { exact: true }).click()
  await list.getByText('Fixture vnc', { exact: true }).waitFor()
  await view.getByText('列表', { exact: true }).click()
  await view.getByRole('textbox', { name: '搜索授权资产' }).fill('mysql')
  assert.deepEqual(await list.locator('.arco-tag').allTextContents(), ['MYSQL'])
  await connect('mysql')
  await connectedDatabase.waitFor()
  const db = page.locator('.database-console:visible')
  const terminalInput = db.getByRole('textbox', { name: '数据库命令行' })
  const output = text => db.locator('.xterm-rows').filter({ hasText: text }).waitFor()
  const commands = () => calls.filter(call => call.name.startsWith('/fortress/database/sessions/') && call.name.endsWith('/commands'))
  async function submitCommand() {
    await Promise.all([
      page.waitForResponse(response => response.url().includes('/fortress/database/sessions/') && response.url().endsWith('/commands')),
      page.keyboard.press('Enter')
    ])
  }
  async function pasteCommand(text) {
    await terminalInput.evaluate((input, text) => {
      const clipboardData = new DataTransfer()
      clipboardData.setData('text/plain', text)
      input.dispatchEvent(new ClipboardEvent('paste', { clipboardData, bubbles: true, cancelable: true }))
    }, text)
  }
  assert.ok((await db.locator('.terminal-screen').boundingBox()).height > 500)
  await output('mysql>')
  await db.locator('.xterm-helper-textarea:focus').waitFor({ state: 'attached' })
  await page.keyboard.type('SELECT')
  await page.keyboard.press('Enter')
  await output('->')
  assert.equal(commands().length, 0)
  await tab(vncLabel).click()
  await connectedDesktop.waitFor()
  await tab(mysqlLabel).click()
  await connectedDatabase.waitFor()
  await page.keyboard.type('2;')
  await page.keyboard.press('ArrowLeft')
  await page.keyboard.press('Backspace')
  await page.keyboard.type('1')
  await submitCommand()
  assert.deepEqual(commands().at(-1).data, { command: 'SELECT\n1;' })
  await output('Fixture-查询')
  await page.keyboard.press('ArrowUp')
  await output('SELECT↵1;')
  await page.keyboard.press('Control+c')
  await output('^C')
  await pasteCommand("SELECT\n '中文';\n")
  await output('中文')
  await page.setViewportSize({ width: 960, height: 750 })
  assert.equal(commands().length, 1)
  await submitCommand()
  assert.deepEqual(commands().at(-1).data, { command: "SELECT\n '中文';" })
  await connectedDatabase.waitFor()
  await page.setViewportSize({ width: 1500, height: 850 })
  await page.keyboard.press('Control+Shift+F')
  const search = db.getByPlaceholder('搜索终端输出')
  await search.fill('Fixture-查询')
  await db.getByRole('button', { name: '下一处', exact: true }).click()
  assert.equal(await db.getByText('未找到匹配内容').count(), 0)
  await search.press('Escape')
  await db.locator('.xterm-helper-textarea:focus').waitFor({ state: 'attached' })
  await page.keyboard.type('SELECT blocked;')
  await submitCommand()
  await output('测试策略拒绝')
  await connectedDatabase.waitFor()
  assert.equal(await page.locator('.el-message--error').count(), 0)
  await page.keyboard.type('SELECT reviewed;')
  await submitCommand()
  await output('等待审批')
  approvalStatus = 'APPROVED'
  await page.keyboard.press('ArrowUp')
  await submitCommand()
  await output('已通过。')
  assert.equal(commands().at(-1).data.approvalId, undefined)
  await page.keyboard.press('ArrowUp')
  await submitCommand()
  assert.deepEqual(commands().at(-1).data, { command: 'SELECT reviewed;', approvalId: 'fixture-review' })
  await connectedDatabase.waitFor()
  await tab(vncLabel).click()
  await connectedDesktop.waitFor()
  await tab(mysqlLabel).click()
  await connectedDatabase.waitFor()
  await Promise.all([
    page.waitForResponse(response => response.url().endsWith('/fixture-mysql/close') && response.request().method() === 'POST'),
    closeTab(mysqlLabel)
  ])
  await connectedDesktop.waitFor()
  assert.equal(calls.filter(call => call.name === '/fortress/desktop/tickets').length, 1)

  await newConnection.click()
  await view.getByRole('textbox', { name: '搜索授权资产' }).fill('')
  await connect('postgresql')
  await output('postgres=#')
  await page.keyboard.type('SELECT 3;')
  await submitCommand()
  assert.deepEqual(commands().at(-1).data, { command: 'SELECT 3;' })
  await output('Fixture-查询')
  await closeTab('192.0.2.10 · POSTGRESQL')
  await newConnection.click()
  await connect('redis')
  await output('redis>')
  await page.keyboard.type('PING')
  await submitCommand()
  assert.deepEqual(commands().at(-1).data, { command: 'PING' })
  await output('PONG')
  await page.keyboard.type('ECHO closed')
  await submitCommand()
  await output('会话已结束')
  assert.equal(await db.getByRole('button', { name: '断开连接' }).isDisabled(), true)
  await closeTab('192.0.2.10 · REDIS')
  await newConnection.click()
  await list.getByRole('button', { name: /Fixture plugin/ }).click()
  await page.getByText('此协议不支持网页连接', { exact: true }).waitFor()
  assert.equal(calls.some(call => call.name === '/fortress/my/accounts' && call.endpoint === 'entry-plugin'), false)
  await connect('ssh')
  await page.locator('.ssh-console').getByText('已连接', { exact: true }).waitFor()
  assert.equal(await screenshot.isEnabled(), true)
  assert.equal(calls.find(call => call.name === '/fortress/ssh/tickets').data.protocol, 'ssh')
  await page.getByRole('button', { name: '文件管理', exact: true }).click()
  const files = page.getByRole('complementary', { name: 'SFTP 文件管理' })
  await files.getByText('logs', { exact: true }).waitFor()
  assert.equal(await files.getByText('.hidden', { exact: true }).count(), 0)
  await files.getByRole('checkbox').check()
  await files.getByText('.hidden', { exact: true }).waitFor()
  assert.equal(await files.getByRole('button', { name: '删除' }).count(), 0)
  await files.getByText('logs', { exact: true }).dblclick()
  await files.getByText(/此目录没有可见文件/).waitFor()
  assert.equal(await files.getByRole('textbox').inputValue(), '/data/logs')
  await files.locator('input[type=file]').setInputFiles({ name: 'sample.bin', mimeType: 'application/octet-stream', buffer: Buffer.from([0, 255, 65]) })
  await files.getByText(/已完成/).waitFor()
  assert.equal(calls.find(c => c.name.endsWith('/transfers')).data.path, '/data/logs/sample.bin')
  assert.deepEqual(calls.find(c => c.name.endsWith('/upload')).data, Buffer.from([0, 255, 65]))
  await files.getByRole('button', { name: '收起文件管理' }).click()
  assert.equal(await page.locator('.ssh-console .xterm').isVisible(), true)
  await rail.getByRole('button', { name: '主题设置', exact: true }).click()
  const themeSettings = page.getByRole('region', { name: '主题设置', exact: true })
  await themeSettings.waitFor()
  await closeTab(sshLabel)
  assert.equal(await themeSettings.isVisible(), true)
  await closeTab('主题设置')
  await connectedDesktop.waitFor()
  // Add a separate SSH entry on the same asset/IP; another asset's SSH account is never selected.
  rows.push({ ...rows.find(r => r.protocol === 'vnc'), protocol: 'ssh', fortressEndpointId: 'vnc-files', loginApprovalRequired: false })
  await newConnection.click()
  await page.getByRole('button', { name: '刷新授权' }).click()
  await list.locator('.arco-tag').filter({ hasText: 'SSH' }).nth(1).waitFor()
  await tab(vncLabel).click()
  await desktop.getByRole('button', { name: '文件传输' }).click()
  await page.getByRole('dialog', { name: '连接资产' }).getByRole('button', { name: '网页登录', exact: true }).click()
  await desktop.getByText('logs', { exact: true }).waitFor()
  const fileLogin = calls.filter(c => c.name === '/fortress/ssh/tickets').at(-1).data
  assert.equal(fileLogin.endpointId, 'vnc-files')
  assert.equal(fileLogin.filesOnly, true)
  await desktop.getByRole('button', { name: '断开文件会话' }).click()
  assert.equal(await connectedDesktop.isVisible(), true)
  await closeTab(vncLabel)
  await list.first().waitFor()
  await list.getByRole('button', { name: /Fixture ssh/ }).click()
  const dialog = page.getByRole('dialog', { name: '连接资产' })
  await dialog.getByText('SFTP 文件管理', { exact: true }).click()
  await dialog.getByRole('button', { name: '网页登录', exact: true }).click()
  await files.getByText('logs', { exact: true }).waitFor()
  assert.equal(calls.filter(c => c.name === '/fortress/ssh/tickets').at(-1).data.filesOnly, true)
  assert.equal(await page.locator('.ssh-console .xterm').count(), 0)
  assert.equal(await screenshot.isDisabled(), true)
  await closeTab('192.0.2.10 · SFTP')
  await list.first().waitFor()
  assert.equal(await topTabs.count(), 1)
  assert.equal(context.pages().length, 1)
  assert.deepEqual(errors, [])
  console.log('Multi-protocol terminal: all authorized protocols listed; database prompts, line editing, paste, history, inline results/errors, and command approval verified alongside SSH and VNC tabs.')
} finally {
  await browser?.close()
  await new Promise(resolve => server.close(resolve))
}
