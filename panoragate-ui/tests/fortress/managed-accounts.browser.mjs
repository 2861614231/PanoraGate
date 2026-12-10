import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import http from 'node:http'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

// Exercises the production SPA against isolated metadata fixtures, never real credentials or assets.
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

const base = `http://127.0.0.1:${server.address().port}`
const accountsPath = '/fortress/credentials/accounts', assetsPath = '/fortress/resources/assets'
const menus = [{ path: '/fortress/credentials', component: 'Layout', meta: { title: '账号管理', icon: 'user' }, children: [
  { name: 'FortressAccounts', path: 'accounts', component: 'fortress/accounts/index', meta: { title: '托管账号', icon: 'lock' } }
] }, { path: '/fortress/resources', component: 'Layout', meta: { title: '资源管理', icon: 'server' }, children: [
  { name: 'FortressAssets', path: 'assets', component: 'fortress/assets/index', meta: { title: '资产管理', icon: 'server' } }
] }]
const groups = [{ id: 'production', groupName: '生产环境' }, { id: 'lab', groupName: '测试环境' }]
const assets = Array.from({ length: 12 }, (_, i) => ({ id: `host-${i + 1}`, assetName: i === 0 ? '公网 Linux' : i === 1 ? '备用数据库' : `应用节点 ${i + 1}`,
  assetGroupId: i < 5 ? 'production' : 'lab', assetGroupName: i < 5 ? '生产环境' : '测试环境', enabled: i !== 1 && i !== 11,
  systemType: i === 1 ? '' : 'linux', addresses: [`192.0.2.${i + 10}`] }))
const endpoint = (host, protocol, sourcePort, enabled = true) => ({ id: `${host.id}-${protocol}`, componentName: protocol.toUpperCase(),
  protocol, sourcePort, enabled, defaultIp: host.addresses[0] })
const endpointsFor = host => host === assets[0] ? [endpoint(host, 'ssh', 22), endpoint(host, 'mysql', 3306, false)]
  : [endpoint(host, host === assets[1] ? 'mysql' : 'ssh', host === assets[1] ? 3306 : 22)]
const accounts = [
  { id: 'root-1', fortressEndpointId: 'host-1-ssh', protocol: 'ssh', account: 'root', passwordConfigured: true, paramConfigured: false },
  { id: 'reader-1', fortressEndpointId: 'host-1-mysql', protocol: 'mysql', account: 'db_reader', passwordConfigured: false, paramConfigured: true }
]

async function assertHostSplit(sidebar, content) {
  const [left, right] = await Promise.all([sidebar.boundingBox(), content.boundingBox()])
  assert.ok(left && right, 'Both layout columns are visible')
  assert.equal(left.width, 224, 'The sidebar uses the asset management width')
  assert.ok(Math.abs(left.y - right.y) <= 2, 'Both columns start on the same row')
  assert.ok(Math.abs(right.x - left.x - left.width - 16) <= 1, 'Both columns use the asset management gap')
}

let browser
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  const permissions = ['fortress:account:list', 'fortress:account:edit', 'fortress:asset:list']
  const requests = [], errors = [], writes = []
  async function newPage(permissions) {
    const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    await context.addCookies([{ name: 'PanoraGate-Token', value: 'fixture-token', url: base }])
    await context.route('**/prod-api/**', async route => {
      const request = route.request(), url = new URL(request.url()), name = url.pathname.slice('/prod-api'.length)
      requests.push({ name, params: Object.fromEntries(url.searchParams) })
      let result = { data: [] }
      if (name === '/getInfo') result = { user: { userId: 2, userName: 'fixture' }, roles: ['operator'], permissions }
      else if (name === '/getRouters') result = { data: permissions.includes('fortress:asset:list') ? menus : menus.slice(0, 1) }
      else if (name === '/fortress/host-groups') result.data = groups
      else if (name === '/fortress/assets') result.data = assets
      else if (name === '/system/dict/data/type/fortress_system_type') result.data = [{ dictValue: 'linux', dictLabel: 'Linux', status: '0' }]
      else if (name === '/fortress/account-assets') {
        const { keyword = '', group, enabled, pageNum, pageSize } = Object.fromEntries(url.searchParams)
        const matching = assets.filter(asset => (!group || group === asset.assetGroupId) &&
          [asset.assetName, ...asset.addresses].some(value => value.toLowerCase().includes(keyword.toLowerCase())))
        const filtered = matching.filter(asset => enabled === undefined || String(asset.enabled) === enabled)
        const offset = (Number(pageNum) - 1) * Number(pageSize)
        result.data = { items: filtered.slice(offset, offset + Number(pageSize)), total: filtered.length,
          enabledCount: matching.filter(asset => asset.enabled).length, disabledCount: matching.filter(asset => !asset.enabled).length }
      } else if (name.startsWith('/fortress/account-schema/')) result.data = { fields: [] }
      else if (name.startsWith('/fortress/assets/')) {
        const [, , , id, section] = name.split('/'), host = assets.find(asset => asset.id === id)
        result.data = section === 'accounts' ? (id === 'host-1' ? accounts : [])
          : { ...host, ips: host.addresses.map(ipAddress => ({ ipAddress })), endpoints: endpointsFor(host) }
      }
      if (request.method() !== 'GET') writes.push(request.method() + ' ' + name)
      await route.fulfill({ json: { code: 200, ...result } })
    })
    const page = await context.newPage()
    page.on('pageerror', error => errors.push(error.message))
    page.setDefaultTimeout(7500)
    return page
  }

  const page = await newPage(permissions)
  await page.goto(base + accountsPath)
  const picker = page.getByRole('region', { name: '选择资产' })
  const panel = page.getByRole('region', { name: '托管账号列表' })
  const toolbar = panel.locator('.accounts-toolbar')
  const refresh = toolbar.getByRole('button', { name: '刷新', exact: true })
  const add = toolbar.getByRole('button', { name: '新增账号', exact: true })
  const groupLink = picker.getByRole('link', { name: '分组管理' })
  const searchAssets = picker.getByRole('textbox', { name: '搜索资产名称或 IP' })
  const searchAccounts = panel.getByRole('textbox', { name: '搜索当前资产的账号' })
  const root = panel.getByRole('row').filter({ hasText: 'root' })
  const mysql = panel.getByRole('row').filter({ hasText: 'db_reader' })
  await root.waitFor()
  assert.equal(await page.getByLabel('资产概览', { exact: true }).count(), 0)
  await toolbar.getByText('公网 Linux', { exact: true }).waitFor()
  assert.equal(await picker.getByRole('button', { name: /公网 Linux/ }).getAttribute('aria-pressed'), 'true')
  await groupLink.waitFor()
  await picker.getByText('全部分组', { exact: true }).waitFor()
  await picker.getByText('共 12 台', { exact: true }).waitFor()
  const allAccounts = toolbar.getByRole('tab', { name: '全部账号 (2)' })
  const protocolTabs = await allAccounts.boundingBox()
  assert.ok(protocolTabs)
  for (const button of [refresh, add]) {
    const bounds = await button.boundingBox()
    assert.ok(bounds && bounds.x > protocolTabs.x + protocolTabs.width)
    assert.ok(Math.abs(bounds.y + bounds.height / 2 - protocolTabs.y - protocolTabs.height / 2) <= 2)
  }
  await root.getByText('托管密码', { exact: true }).waitFor()
  await mysql.getByText('连接时输入', { exact: true }).waitFor()
  assert.equal(await root.locator('.account-entry-status').textContent(), '启用')
  assert.equal(await mysql.locator('.account-entry-status').textContent(), '停用')
  const layout = page.locator('.accounts-layout')
  assert.equal(await layout.and(page.locator('.pg-page-body')).count(), 1)
  assert.equal(await layout.locator(':scope > .pg-page-body').count(), 0)
  await assertHostSplit(picker, panel)
  await page.waitForFunction(() => {
    const picker = document.querySelector('.account-asset-picker')?.getBoundingClientRect()
    const panel = document.querySelector('.accounts-panel')?.getBoundingClientRect()
    return picker && panel && Math.abs(picker.bottom - panel.bottom) <= 2 && panel.bottom <= window.innerHeight
  })
  if (process.env.VT_ACCOUNT_SCREENSHOT) {
    await page.screenshot({ animations: 'disabled', path: process.env.VT_ACCOUNT_SCREENSHOT })
    await page.setViewportSize({ width: 1440, height: 704 })
    await page.screenshot({ animations: 'disabled', path: process.env.VT_ACCOUNT_SCREENSHOT.replace(/\.png$/, '-short.png') })
    await page.setViewportSize({ width: 1440, height: 900 })
  }

  await Promise.all([
    page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/assets/host-1/accounts')),
    refresh.click()
  ])
  await add.click()
  const addEditor = page.getByRole('dialog', { name: '新增托管账号' })
  await addEditor.getByText('公网 Linux', { exact: true }).waitFor()
  await addEditor.getByRole('button', { name: '取消' }).click()
  await addEditor.waitFor({ state: 'hidden' })

  await panel.getByRole('tab', { name: 'MYSQL (1)' }).click()
  assert.equal(await root.count(), 0)
  await mysql.waitFor()
  await searchAccounts.fill('missing')
  await panel.getByText('没有匹配的账号', { exact: true }).waitFor()
  await searchAccounts.fill('reader')
  await panel.getByTitle('卡片视图', { exact: true }).click()
  const card = panel.getByRole('article').filter({ hasText: 'db_reader' })
  await card.waitFor()
  await card.getByRole('button', { name: '编辑 db_reader' }).click()
  const editor = page.getByRole('dialog', { name: '编辑托管账号' })
  await editor.waitFor()
  assert.equal(await editor.locator('input[type="password"]').inputValue(), '')
  await editor.getByRole('button', { name: '取消' }).click()
  await editor.waitFor({ state: 'hidden' })
  await card.getByRole('button', { name: 'db_reader 的更多操作' }).click()
  await page.getByRole('menuitem', { name: '删除账号' }).waitFor()
  await page.keyboard.press('Escape')
  await panel.getByTitle('列表视图', { exact: true }).click()
  await mysql.waitFor()

  await picker.getByRole('navigation', { name: '资产分页' }).locator('.btn-next').click()
  await picker.getByRole('button', { name: /应用节点 12/ }).waitFor()
  assert.equal(requests.filter(request => request.name === '/fortress/account-assets').at(-1).params.pageNum, '2')
  await picker.getByText('停用 (2)', { exact: true }).click()
  await picker.getByText('共 2 台', { exact: true }).waitFor()
  const disabledPage = requests.filter(request => request.name === '/fortress/account-assets').at(-1).params
  assert.equal(disabledPage.enabled, 'false')
  assert.equal(disabledPage.pageNum, '1')
  await picker.getByRole('button', { name: /备用数据库/ }).click()
  await toolbar.getByText('备用数据库', { exact: true }).waitFor()
  assert.equal(await picker.getByRole('button', { name: /备用数据库/ }).getAttribute('aria-pressed'), 'true')
  await panel.getByText('暂无托管账号', { exact: true }).waitFor()
  assert.equal(await searchAccounts.inputValue(), '')
  await searchAssets.fill('192.0.2.11')
  await picker.getByText('共 1 台', { exact: true }).waitFor()
  await picker.getByRole('combobox', { name: '资产分组' }).click()
  await page.getByRole('option', { name: '测试环境', exact: true }).click()
  await picker.getByText('没有匹配的资产', { exact: true }).waitFor()

  await page.setViewportSize({ width: 850, height: 820 })
  await assertHostSplit(picker, panel)
  await page.setViewportSize({ width: 640, height: 820 })
  const [stackedPicker, stackedPanel] = await Promise.all([picker.boundingBox(), panel.boundingBox()])
  assert.ok(stackedPicker.y + stackedPicker.height <= stackedPanel.y)
  assert.ok(Math.abs(stackedPicker.x - stackedPanel.x) <= 1 && Math.abs(stackedPicker.width - stackedPanel.width) <= 1)
  assert.ok(await layout.evaluate(node => node.scrollWidth <= node.clientWidth + 1))
  if (process.env.VT_ACCOUNT_SCREENSHOT) {
    await page.screenshot({ animations: 'disabled', path: process.env.VT_ACCOUNT_SCREENSHOT.replace(/\.png$/, '-narrow.png') })
  }
  await page.setViewportSize({ width: 1440, height: 900 })
  await groupLink.click()
  await page.waitForURL(base + assetsPath)
  const hostRow = page.getByRole('row').filter({ hasText: '公网 Linux' })
  await hostRow.waitFor()
  await assertHostSplit(page.getByRole('complementary', { name: '主机分组' }), page.locator('.host-list'))
  await hostRow.getByRole('button', { name: '详情' }).click()
  await page.getByRole('tab', { name: '账号配置' }).click()
  const embedded = page.getByRole('dialog').getByRole('region', { name: '托管账号列表' })
  await embedded.getByRole('row').filter({ hasText: 'root' }).waitFor()
  assert.equal(await embedded.getByRole('tab', { name: '全部账号 (2)' }).count(), 0)
  assert.equal(await embedded.getByRole('button', { name: '新增账号' }).count(), 1)

  const reader = await newPage(['fortress:account:list'])
  await reader.goto(base + accountsPath)
  await reader.getByRole('row').filter({ hasText: 'root' }).waitFor()
  assert.equal(await reader.getByRole('button', { name: '新增账号' }).count(), 0)
  assert.equal(await reader.getByRole('button', { name: '编辑 root' }).count(), 0)
  assert.equal(await reader.getByRole('link', { name: '分组管理' }).count(), 0)
  assert.deepEqual(writes, [])
  assert.deepEqual(errors, [])
  console.log('Managed accounts: responsive layout, asset paging/status/group, account views, dialogs and permissions verified.')
} finally {
  await browser?.close()
  await new Promise(resolve => server.close(resolve))
}
