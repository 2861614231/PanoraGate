import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import http from 'node:http'
import { fileURLToPath } from 'node:url'
import { createRequire } from 'node:module'
import { createHash } from 'node:crypto'
import { recordCrc } from '../../src/utils/vncFrameDecoder.js'

// Test the production SPA, including the authorized asset dialog, real new tab and its Worker.
// Run npm run build:prod first. All API and WebSocket responses below are isolated fixtures.
const root = fileURLToPath(new URL('../../../', import.meta.url))
const dist = process.env.VT_UI_DIST || path.join(root, 'panoragate-ui', 'dist')
const requireRuntime = createRequire(process.env.VT_NODE_MODULES ? path.join(process.env.VT_NODE_MODULES, 'package.json') : import.meta.url)
const { chromium } = requireRuntime('playwright')
const index = await fs.readFile(path.join(dist, 'index.html'))
const mime = { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.png': 'image/png' }
const server = http.createServer(async (req, res) => {
  const pathname = new URL(req.url, 'http://localhost').pathname
  if (!path.extname(pathname)) { res.setHeader('Content-Type', 'text/html'); res.end(index); return }
  const file = path.resolve(dist, '.' + pathname)
  if (!file.startsWith(path.resolve(dist) + path.sep)) { res.writeHead(404).end(); return }
  try { const body = await fs.readFile(file); res.setHeader('Content-Type', mime[path.extname(file)] || 'application/octet-stream'); res.end(body) }
  catch { res.writeHead(404).end() }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const base = `http://127.0.0.1:${server.address().port}`
const endpointId = 'fixture-entry', ipId = 'fixture-ip', accountId = 'vnc-root'
const asset = { fortressAssetId: 'fixture-asset', fortressEndpointId: endpointId, fortressAssetIpId: ipId,
  protocol: 'vnc', assetName: 'VNC fixture', componentName: 'VNC 服务', ipAddress: '192.0.2.11', port: 5900, manualLogin: true, loginApprovalRequired: false }
const menu = { path: '/fortress/workbench/targets', name: 'FixtureTargets', hidden: true, component: 'fortress/targets/index', meta: { title: '我的资产' } }

function packet(type, sequence, payload = Buffer.alloc(0)) {
  const bytes = Buffer.alloc(32 + payload.length)
  bytes.writeUInt32BE(0x534d5641); bytes[4] = 1; bytes[5] = type
  bytes.writeBigUInt64BE(BigInt(sequence), 8); bytes.writeUInt32BE(payload.length, 24); payload.copy(bytes, 32)
  bytes.writeUInt32BE(recordCrc(bytes), 28)
  return bytes
}
const dimensions = Buffer.alloc(8); dimensions.writeUInt32BE(1920); dimensions.writeUInt32BE(1200, 4)
const rectangle = Buffer.alloc(20); rectangle.writeUInt16BE(1920, 4); rectangle.writeUInt16BE(1200, 6)
rectangle.writeInt32BE(2, 8); rectangle.set([160, 102, 35, 0], 16)
const handshakes = [], closeRequests = [], ticketHeaders = [], upgraded = new Set()
const websocketFrame = (opcode, data) => {
  const payload = Buffer.from(data)
  assert.ok(payload.length < 126, 'loopback fixture only emits short frames')
  return Buffer.concat([Buffer.from([0x80 | opcode, payload.length]), payload])
}
server.on('upgrade', (request, socket, head) => {
  if (request.url !== '/prod-api/fortress/desktop/ws') { socket.destroy(); return }
  upgraded.add(socket); socket.on('close', () => upgraded.delete(socket))
  socket.on('error', () => socket.destroy()) // The test also closes an active tab without a close frame.
  ticketHeaders.push(request.headers['sec-websocket-protocol'])
  const digest = createHash('sha1').update(request.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64')
  const sessionId = `fixture-session-${handshakes.length + 1}`
  handshakes.push(sessionId)
  socket.write('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n' +
    `Sec-WebSocket-Accept: ${digest}\r\nSec-WebSocket-Protocol: panoragate\r\n\r\n`)
  for (const data of [{ type: 'session', sessionId, accountName: 'root', manualLogin: false }, { type: 'ready', transport: 'rfb' }]) {
    socket.write(websocketFrame(1, JSON.stringify(data)))
  }
  for (const record of [packet(1, 1, dimensions), packet(2, 2, rectangle), packet(3, 3)]) socket.write(websocketFrame(2, record))
  let pending = Buffer.alloc(0), closing = false
  function receive(chunk) {
    pending = Buffer.concat([pending, chunk])
    while (!closing && pending.length >= 2) {
      const opcode = pending[0] & 15, length = pending[1] & 127
      if (!(pending[1] & 0x80) || length >= 126) { socket.destroy(); return }
      if (pending.length < length + 6) return
      const payload = Buffer.alloc(length)
      for (let i = 0; i < length; i++) payload[i] = pending[i + 6] ^ pending[2 + (i % 4)]
      pending = pending.subarray(length + 6)
      const requested = opcode === 1 && payload.toString() === '{"type":"close"}'
      if (requested || opcode === 8) {
        if (requested) closeRequests.push(sessionId)
        closing = true
        socket.end(websocketFrame(8, Buffer.from([3, 232]))) // normal 1000
      }
    }
  }
  socket.on('data', receive)
  if (head.length) receive(head)
})

let browser
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  const context = await browser.newContext({ viewport: { width: 1900, height: 850 } })
  await context.addCookies([{ name: 'PanoraGate-Token', value: 'fixture-token', url: base }])
  const tickets = [], errors = []
  context.on('page', page => page.on('pageerror', error => errors.push(error.message)))
  let passwordConfigured = true
  await context.route('**/prod-api/**', async route => {
    const url = new URL(route.request().url()), name = url.pathname.slice('/prod-api'.length)
    let result
    switch (name) {
      case '/getInfo': result = { user: { userId: 2, userName: 'fixture', nickName: 'Fixture' }, roles: ['operator'], permissions: ['fortress:target:list'] }; break
      case '/getRouters': result = { data: [menu] }; break
      case '/fortress/my/targets': result = { data: [asset], hostGroups: [] }; break
      case '/fortress/my/accounts': result = { data: [{ id: accountId, account: 'root', passwordConfigured }] }; break
      case '/fortress/my/login-approval-required': result = { data: false }; break
      case '/fortress/desktop/tickets': tickets.push(route.request().postDataJSON()); result = { data: { ticket: `fixture-ticket-${tickets.length}` } }; break
      default: result = { data: [] }
    }
    await route.fulfill({ json: { code: 200, ...result } })
  })
  const page = await context.newPage()
  await page.goto(`${base}/fortress/workbench/targets`)
  const assetsPanel = page.locator('.pg-page-body').filter({ has: page.getByRole('heading', { name: '资产分类' }) })
  const category = assetsPanel.getByRole('button', { name: /远程桌面/ })
  const search = assetsPanel.getByRole('textbox', { name: '搜索授权资产' })
  const assetCards = assetsPanel.locator('.pg-target-card')
  await assetCards.getByRole('heading', { name: asset.assetName }).waitFor()
  assert.equal(await assetsPanel.count(), 1)
  assert.equal(await assetsPanel.locator('.pg-page-body').count(), 0)
  assert.equal(await assetsPanel.locator('.pg-target-filter').evaluate(node => getComputedStyle(node).borderTopWidth), '0px')
  assert.equal(await assetsPanel.getByRole('link', { name: '运维终端' }).count(), 1)
  assert.ok(await category.evaluate(node => node.getBoundingClientRect().right < document.querySelector('.pg-target-filter').getBoundingClientRect().left))
  await category.click()
  assert.equal(await category.getAttribute('aria-pressed'), 'true')
  await search.fill('不存在的资产')
  await assetsPanel.getByText('没有匹配的资产，请调整筛选条件').waitFor()
  await search.fill('192.0.2.11')
  await assetsPanel.getByText('共 1 个连接入口').waitFor()
  await assetsPanel.getByText('列表', { exact: true }).click()
  await assetsPanel.getByRole('row').filter({ hasText: asset.assetName }).waitFor()
  await assetsPanel.getByText('卡片', { exact: true }).click()
  await page.setViewportSize({ width: 600, height: 850 })
  assert.ok(await category.evaluate(node => node.getBoundingClientRect().bottom < document.querySelector('.pg-target-filter').getBoundingClientRect().top))
  await assetCards.getByRole('heading', { name: asset.assetName }).waitFor()
  await page.setViewportSize({ width: 1900, height: 850 })
  await search.fill('')
  const openDialog = async () => {
    await page.getByRole('button', { name: '选择账号并连接' }).click()
    const dialog = page.getByRole('dialog', { name: '连接资产' })
    await dialog.getByRole('radio', { name: 'root', exact: true }).waitFor({ state: 'attached' })
    assert.equal(await dialog.getByRole('radio', { name: 'root', exact: true }).isChecked(), true)
    return dialog
  }
  let dialog = await openDialog()
  await dialog.getByText('将使用服务端保存的托管 VNC 密码，无需手动输入。', { exact: true }).waitFor()
  assert.equal(await dialog.locator('input[type="text"], input[type="password"]').count(), 0)
  const [viewer] = await Promise.all([page.waitForEvent('popup'), dialog.getByRole('button', { name: '网页登录' }).click()])
  await viewer.getByText('已连接', { exact: true }).waitFor()
  await viewer.getByText('授权账号：root', { exact: true }).waitFor()
  assert.deepEqual(tickets, [{ endpointId, ipId, protocol: 'vnc', accountId, approvalId: null, width: 1280, height: 720 }])
  const measure = () => viewer.locator('.desktop-frame').evaluate(element => {
    const canvas = element.getBoundingClientRect(), surface = element.parentElement.getBoundingClientRect()
    const viewport = element.closest('.desktop-viewport').getBoundingClientRect()
    return { width: canvas.width, height: canvas.height, x: canvas.left, hitWidth: surface.width, rightGap: innerWidth - canvas.right,
      viewportWidth: viewport.width - 4, viewportHeight: viewport.height - 4 }
  })
  const fit = await measure()
  assert.ok(fit.width > 1000 && Math.abs(fit.width - fit.height * 1.6) < 1)
  assert.ok(Math.abs(fit.hitWidth - fit.width) < 1 && Math.abs(fit.x - fit.rightGap) < 1)
  const output = path.join(root, 'target', 'desktop-account-verification')
  await fs.mkdir(output, { recursive: true })
  await viewer.screenshot({ path: path.join(output, 'managed-vnc.png') })

  const enter = viewer.getByRole('button', { name: '全屏', exact: true })
  const exit = viewer.getByRole('button', { name: '退出全屏', exact: true })
  const fullscreen = () => viewer.waitForFunction(() => document.fullscreenElement?.classList.contains('desktop-console'))
  const windowed = () => viewer.waitForFunction(() => document.fullscreenElement === null)
  await enter.click(); await fullscreen(); await exit.waitFor()
  const full = await measure()
  assert.ok(Math.abs(full.width - Math.min(full.viewportWidth, full.viewportHeight * 1.6)) < 1)
  assert.ok(Math.abs(full.width - full.height * 1.6) < 1 && Math.abs(full.hitWidth - full.width) < 1)
  await viewer.screenshot({ path: path.join(output, 'managed-vnc-fullscreen.png') })
  await viewer.keyboard.press('Escape'); await windowed(); await enter.waitFor()
  await enter.click(); await fullscreen(); await exit.click(); await windowed()
  await enter.click(); await fullscreen()
  await viewer.getByRole('button', { name: '断开连接' }).click()
  await windowed()
  await viewer.locator('.desktop-frame').waitFor({ state: 'detached' })
  await viewer.getByRole('status').filter({ hasText: '连接已关闭' }).waitFor()
  assert.deepEqual(closeRequests, ['fixture-session-1'])

  // A new tab can show the exact same remote pixels; it still gets a different ticket and backend ID.
  dialog = await openDialog()
  const [reconnected] = await Promise.all([page.waitForEvent('popup'), dialog.getByRole('button', { name: '网页登录' }).click()])
  await reconnected.getByText('已连接', { exact: true }).waitFor()
  assert.equal(await reconnected.locator('.session-id').textContent(), 'fixture-session-2')
  assert.deepEqual(handshakes, ['fixture-session-1', 'fixture-session-2'])
  assert.deepEqual(ticketHeaders, ['panoragate, ticket.fixture-ticket-1', 'panoragate, ticket.fixture-ticket-2'])
  assert.equal(await viewer.locator('.desktop-frame').count(), 0)
  assert.equal(tickets.length, 2)
  await reconnected.close()
  await viewer.close()
  passwordConfigured = false
  dialog = await openDialog()
  await dialog.getByText('该授权账号未保存 VNC 密码，仅需输入本次连接的密码。', { exact: true }).waitFor()
  assert.equal(await dialog.locator('input[type="text"]').count(), 0)
  assert.equal(await dialog.locator('input[type="password"]').count(), 1)
  assert.equal(await dialog.getByRole('button', { name: '网页登录' }).isDisabled(), true)
  await dialog.getByText('手动输入', { exact: true }).click()
  await dialog.getByText('授权账号', { exact: true }).waitFor({ state: 'hidden' })
  assert.equal(await dialog.locator('input[type="text"]').count(), 0) // Traditional VNC manual login is password-only, too.
  assert.deepEqual(errors, [])
  console.log(JSON.stringify({ authorizedRootDefault: true, noRedundantCredentialInputs: true, realPopup: true,
    ticketUsesOnlyAccountId: true, centeredViewer: true, fullscreenKeepsAspectRatio: true, exitsFullscreenViaEscapeButtonAndDisconnect: true,
    missingPasswordIsExplicit: true, closeReachesWebSocket: true, reconnectUsesNewTicketAndSession: true }))
} finally {
  await browser?.close(); upgraded.forEach(socket => socket.destroy()); await new Promise(resolve => server.close(resolve))
}
