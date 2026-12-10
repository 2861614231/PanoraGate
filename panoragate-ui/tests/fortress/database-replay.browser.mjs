import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import http from 'node:http'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

// Exercise the audit UI using a production build and isolated session fixtures.
const dist = path.resolve(process.env.VT_UI_DIST || fileURLToPath(new URL('../../dist', import.meta.url)))
const requireRuntime = createRequire(process.env.VT_NODE_MODULES ? path.join(process.env.VT_NODE_MODULES, 'package.json') : import.meta.url)
const { chromium } = requireRuntime('playwright')
const index = await fs.readFile(path.join(dist, 'index.html'))
const mime = { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.woff2': 'font/woff2' }
const server = http.createServer(async (req, res) => {
  const pathname = new URL(req.url, 'http://localhost').pathname, ext = path.extname(pathname)
  if (!ext) { res.setHeader('Content-Type', 'text/html'); res.end(index); return }
  const file = path.resolve(dist, '.' + pathname)
  if (!file.startsWith(dist + path.sep)) { res.writeHead(404).end(); return }
  try { const body = await fs.readFile(file); res.setHeader('Content-Type', mime[ext] || 'application/octet-stream'); res.end(body) }
  catch { res.writeHead(404).end() }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const base = `http://127.0.0.1:${server.address().port}`, auditPath = '/fortress/audit/sessions'
const menus = [{ path: '/fortress/audit', component: 'Layout', meta: { title: '运维审计', icon: 'monitor' }, children: [
  { name: 'FortressAudit', path: 'sessions', component: 'fortress/audit/index', meta: { title: '会话审计', icon: 'monitor' } }
] }]
const session = (id, source, protocol, state, recordingState) => ({ id, source, protocol, state, recordingState,
  userId: 2, assetName: `${protocol} 测试资产`, hostAddress: '192.0.2.10', accountName: 'operator', entryType: 'WEB' })
const sessions = [
  session('db-mysql', 'database', 'mysql', 'FAILED', 'AUDIT_REPLAY'),
  session('db-postgresql', 'database', 'postgresql', 'CLOSED', 'AUDIT_REPLAY'),
  session('db-redis', 'database', 'redis', 'CLOSED', 'AUDIT_REPLAY'),
  session('db-empty', 'database', 'mysql', 'FAILED', 'NONE'),
  session('db-open', 'database', 'mysql', 'ACTIVE', 'NONE'),
  session('ssh-example', 'ssh', 'ssh', 'FAILED', 'INTERRUPTED'),
  session('vnc-example', 'desktop', 'vnc', 'CLOSED', 'READY')
]
const replays = {
  mysql: { command: 'SELECT 1;', prompt: 'mysql> SELECT 1;', value: '命令结果一' },
  postgresql: { command: 'SELECT 2;', prompt: 'postgres=# SELECT 2;', value: '命令结果二' },
  redis: { command: 'GET sample', prompt: 'redis> GET sample', value: 'Redis 返回值' }
}
const calls = [], errors = []
let browser
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  await context.addCookies([{ name: 'PanoraGate-Token', value: 'fixture-token', url: base }])
  await context.route('**/prod-api/**', async route => {
    const request = route.request(), name = new URL(request.url()).pathname.slice('/prod-api'.length)
    calls.push({ method: request.method(), name })
    let result = { data: [] }
    if (name === '/getInfo') result = { user: { userId: 2, userName: 'fixture' }, roles: ['operator'], permissions: ['fortress:target:list'] }
    else if (name === '/getRouters') result.data = menus
    else if (name === '/fortress/lists/sessions') result.data = { items: sessions, total: sessions.length }
    else if (name === '/fortress/ssh/sessions/ssh-example/recording') {
      return route.fulfill({ contentType: 'application/octet-stream', body: [
        JSON.stringify({ version: 2, width: 100, height: 24 }), JSON.stringify([0, 'o', '原有 SSH 回放\r\n'])
      ].join('\n') })
    } else if (name.startsWith('/fortress/database/sessions/db-') && name.endsWith('/replay')) {
      const protocol = name.split('/').at(-2).slice(3), fixture = replays[protocol]
      result.data = { protocol, state: protocol === 'mysql' ? 'FAILED' : 'CLOSED', limited: false, events: [
        { phase: 'ATTEMPT', id: '1', commandText: fixture.command, offsetMillis: 0 },
        { phase: 'RESULT', id: '2', attemptId: '1', offsetMillis: 700, outcome: 'SUCCEEDED',
          replyText: JSON.stringify({ columns: ['结果'], rows: [[fixture.value]], affectedRows: -1, truncated: false }) },
        { phase: 'BLOCKED', id: '3', commandText: 'fixture blocked', offsetMillis: 1200, replyText: '测试策略拒绝' }
      ] }
    }
    await route.fulfill({ json: { code: 200, ...result } })
  })
  const page = await context.newPage()
  page.on('pageerror', error => errors.push(error.message))
  page.setDefaultTimeout(7500)
  await page.goto(base + auditPath)
  const row = id => page.getByRole('row').filter({ hasText: id })
  const replayButton = id => row(id).getByRole('button', { name: '录像回放' })
  const dialog = page.getByRole('dialog', { name: '录像回放' })
  const output = text => dialog.locator('.xterm-rows').filter({ hasText: text }).waitFor()
  await replayButton('db-mysql').waitFor()
  assert.equal(await replayButton('db-empty').count(), 0)
  assert.equal(await replayButton('db-open').count(), 0)
  await row('db-empty').getByRole('button', { name: '命令审计' }).waitFor()
  await replayButton('vnc-example').waitFor()
  for (const [protocol, fixture] of Object.entries(replays)) {
    await replayButton(`db-${protocol}`).click()
    await dialog.getByText('由已保存的命令审计重建，不包含逐键输入和光标操作。').waitFor()
    await output('命令审计回放]')
    await dialog.getByRole('button', { name: protocol === 'mysql' ? '从头播放' : '播放', exact: true }).click()
    await output(fixture.prompt)
    await output(fixture.value)
    await output('[未执行] 测试策略拒绝')
    if (protocol === 'mysql') {
      const pending = page.waitForEvent('download')
      await dialog.getByRole('button', { name: '下载录像' }).click()
      const download = await pending
      assert.equal(download.suggestedFilename(), 'db-mysql.cast')
      assert.match(await fs.readFile(await download.path(), 'utf8'), /命令结果一/)
    }
    await page.keyboard.press('Escape')
    await dialog.waitFor({ state: 'hidden' })
  }
  await replayButton('ssh-example').click()
  await output('原有 SSH 回放')
  assert.equal(await dialog.getByText(/命令审计重建/).count(), 0)
  assert.equal(calls.filter(call => call.name.endsWith('/replay')).length, 3)
  assert.equal(calls.some(call => call.method !== 'GET'), false)
  assert.deepEqual(errors, [])
  console.log('Database replay: MySQL, PostgreSQL, Redis, failed/empty/active listing, .cast download and existing SSH replay verified.')
} finally {
  await browser?.close()
  await new Promise(resolve => server.close(resolve))
}
