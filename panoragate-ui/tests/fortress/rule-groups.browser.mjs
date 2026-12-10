import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import http from 'node:http'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

// Production SPA with isolated fixtures; no real rules or role memberships are changed.
const dist = path.resolve(process.env.VT_UI_DIST || fileURLToPath(new URL('../../dist', import.meta.url)))
const requireRuntime = createRequire(process.env.VT_NODE_MODULES ? path.join(process.env.VT_NODE_MODULES, 'package.json') : import.meta.url)
const { chromium } = requireRuntime('playwright')
const index = await fs.readFile(path.join(dist, 'index.html'))
const dictionaries = JSON.parse(await fs.readFile(new URL('../fixtures/ruleDictionaries.json', import.meta.url), 'utf8'))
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
const rulesPath = '/fortress/resources/rules', rolesPath = '/fortress/resources/roles'
const menus = [{ path: '/fortress/resources', component: 'Layout', meta: { title: '资源管理', icon: 'server' }, children: [
  { name: 'FortressRules', path: 'rules', component: 'fortress/rules/index', meta: { title: '规则管理', icon: 'edit' } },
  { name: 'FortressRoles', path: 'roles', component: 'fortress/roles/index', meta: { title: '资源授权', icon: 'user' } }
] }]
const rule = (id, ruleName) => ({ id, ruleName, ruleType: 'COMMAND_BLACKLIST', enabled: true, priority: 0,
  ruleContent: JSON.stringify({ matchMode: 'contains', patterns: ['fixture-pattern'], protocols: ['ssh'] }) })
const permissions = ['fortress:rule:list', 'fortress:rule:edit', 'fortress:role:list', 'fortress:role:edit']
const groups = [
  { id: 'office', groupName: '办公网规则', enabled: true, priority: 0, revision: 2, ruleCount: 1 },
  { id: 'lab', groupName: '实验环境规则', enabled: false, priority: 1, revision: 1, ruleCount: 1 }
]
const roles = [{ roleId: 1, roleName: '运维人员', status: '0' }, { roleId: 2, roleName: '测试人员', status: '1' }]
const writes = [], errors = [], warnings = []
let browser, failGroups = false
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  async function newPage(permissions) {
    const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
    await context.addCookies([{ name: 'PanoraGate-Token', value: 'fixture-token', url: base }])
    await context.route('**/prod-api/**', async route => {
      const request = route.request(), name = new URL(request.url()).pathname.slice('/prod-api'.length), method = request.method()
      let result = { data: [] }
      if (name === '/getInfo') result = { user: { userId: 2, userName: 'fixture' }, roles: ['operator'], permissions }
      else if (name === '/getRouters') result = { data: menus }
      else if (name.startsWith('/system/dict/data/type/')) result.data = dictionaries[name.split('/').at(-1)] || []
      else if (name === '/fortress/roles') result.data = roles
      else if (name.endsWith('/members')) result.data = [{ userId: 4, userName: name.includes('/roles/2/') ? 'tester' : 'operator' }]
      else if (name === '/fortress/rules/global') result.data = [rule('global', '全局检查')]
      else if (name === '/fortress/rules/groups') {
        if (method === 'POST') {
          const row = { ...request.postDataJSON(), id: 'new', ruleCount: 0, revision: 1 }
          groups.push(row); result.data = row
        } else if (failGroups) return route.fulfill({ status: 503, json: { code: 503, msg: 'Fixture unavailable' } })
        else result.data = groups
      } else if (name.startsWith('/fortress/rules/groups/')) {
        const [, , , , id, tail] = name.split('/')
        const position = groups.findIndex(group => group.id === id)
        if (tail === 'rules') result.data = id === 'office' ? [rule('a', '办公命令检查')] : id === 'lab' ? [rule('b', '实验命令检查')] : []
        else if (method === 'PUT') Object.assign(groups[position], request.postDataJSON())
        else if (method === 'DELETE') groups.splice(position, 1)
      }
      if (method !== 'GET') writes.push([method, name])
      await route.fulfill({ json: { code: 200, ...result } })
    })
    const page = await context.newPage()
    page.setDefaultTimeout(7500)
    page.on('pageerror', error => errors.push(error.message))
    page.on('console', event => { if (event.type() === 'warning' && /Failed to resolve component/.test(event.text())) warnings.push(event.text()) })
    return page
  }

  const page = await newPage(permissions)
  await page.goto(base + rulesPath)
  const sidebar = page.getByRole('complementary', { name: '规则组', exact: true })
  const groupList = sidebar.getByRole('navigation', { name: '规则组列表' })
  const detail = page.getByRole('region', { name: '规则项', exact: true })
  const search = sidebar.getByRole('textbox', { name: '搜索规则组' })
  const group = name => groupList.getByRole('button', { name: new RegExp(`^${name}(?: 停用)?$`) })
  const actions = name => groupList.getByRole('button', { name: `规则组操作：${name}`, exact: true })
  await detail.getByRole('row').filter({ hasText: '办公命令检查' }).waitFor()
  await detail.getByText('版本 2 · 1 条规则', { exact: true }).waitFor()
  assert.equal(await group('办公网规则').getAttribute('aria-pressed'), 'true')
  await group('实验环境规则').getByText(/停用/).waitFor()
  await sidebar.getByRole('button', { name: '刷新规则组' }).waitFor()
  if (process.env.VT_RULE_SCREENSHOT) await page.screenshot({ animations: 'disabled', path: process.env.VT_RULE_SCREENSHOT })

  await search.fill('不存在')
  await groupList.getByText('没有匹配的规则组').waitFor()
  await search.fill('实验')
  assert.equal(await group('办公网规则').count(), 0)
  await group('实验环境规则').click()
  await detail.getByRole('row').filter({ hasText: '实验命令检查' }).waitFor()
  await sidebar.getByRole('button', { name: '刷新规则组' }).click()
  await detail.getByRole('row').filter({ hasText: '实验命令检查' }).waitFor()
  assert.equal(await group('实验环境规则').getAttribute('aria-pressed'), 'true')
  await search.fill('')

  // The row menu edits the row it belongs to, even when another group is selected.
  await actions('办公网规则').click()
  await page.getByRole('menuitem', { name: '编辑规则组' }).click()
  const edit = page.getByRole('dialog', { name: '编辑规则组', exact: true })
  assert.equal(await edit.getByRole('textbox', { name: /名称/ }).inputValue(), '办公网规则')
  await edit.getByRole('textbox', { name: /名称/ }).fill('办公网规则（已编辑）')
  await edit.getByRole('button', { name: '保存' }).click()
  await detail.getByRole('heading', { name: /办公网规则（已编辑）/ }).waitFor()
  await sidebar.getByRole('button', { name: '新增规则组' }).click()
  const add = page.getByRole('dialog', { name: '新增规则组', exact: true })
  await add.getByRole('textbox', { name: /名称/ }).fill('临时规则组')
  await add.getByRole('button', { name: '保存' }).click()
  await detail.getByText('该规则组暂无规则').waitFor()
  assert.equal(await group('临时规则组').getAttribute('aria-pressed'), 'true')
  await actions('临时规则组').click()
  await page.getByRole('menuitem', { name: '删除规则组' }).click()
  const confirmation = page.getByRole('dialog', { name: '删除规则组', exact: true })
  await confirmation.getByText(/删除规则组“临时规则组”/).waitFor()
  await confirmation.getByRole('button', { name: '确定' }).click()
  await group('临时规则组').waitFor({ state: 'detached' })
  await detail.getByRole('row').filter({ hasText: '办公命令检查' }).waitFor()
  assert.deepEqual(writes, [['PUT', '/fortress/rules/groups/office'], ['POST', '/fortress/rules/groups'], ['DELETE', '/fortress/rules/groups/new']])

  failGroups = true
  await sidebar.getByRole('button', { name: '刷新规则组' }).click()
  await groupList.getByText('规则组加载失败，请刷新重试').waitFor()
  failGroups = false
  await sidebar.getByRole('button', { name: '刷新规则组' }).click()
  await groupList.getByText('规则组加载失败，请刷新重试').waitFor({ state: 'hidden' })
  await page.getByRole('tab', { name: '全局规则' }).click()
  await page.getByRole('row').filter({ hasText: '全局检查' }).waitFor()
  await sidebar.waitFor({ state: 'hidden' })
  await page.getByRole('tab', { name: '规则组' }).click()
  await page.setViewportSize({ width: 640, height: 820 })
  assert.ok((await sidebar.boundingBox()).y < (await detail.boundingBox()).y)
  assert.ok(await page.locator('.rule-group-workspace').evaluate(node => node.scrollWidth <= node.clientWidth + 1))

  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto(base + rolesPath)
  const roleSidebar = page.getByRole('complementary', { name: '角色', exact: true })
  const roleList = roleSidebar.getByRole('navigation', { name: '角色列表' })
  await page.getByRole('row').filter({ hasText: 'operator' }).waitFor()
  await roleSidebar.getByRole('textbox', { name: '搜索角色' }).fill('测试')
  assert.equal(await roleList.getByRole('button', { name: '运维人员', exact: true }).count(), 0)
  await roleList.getByRole('button', { name: '测试人员 停用', exact: true }).click()
  await page.getByRole('row').filter({ hasText: 'tester' }).waitFor()
  await roleList.getByRole('button', { name: '角色操作：测试人员' }).click()
  await page.getByRole('menuitem', { name: '编辑角色' }).click()
  const roleEditor = page.getByRole('dialog', { name: '编辑角色', exact: true })
  assert.equal(await roleEditor.getByRole('textbox', { name: /角色名/ }).inputValue(), '测试人员')
  await roleEditor.getByRole('button', { name: '取消' }).click()

  const reader = await newPage(['fortress:rule:list'])
  await reader.goto(base + rulesPath)
  await reader.getByRole('row').filter({ hasText: '办公命令检查' }).waitFor()
  assert.equal(await reader.getByRole('button', { name: '新增规则组', exact: true }).count(), 0)
  assert.equal(await reader.getByRole('button', { name: /规则组操作：/ }).count(), 0)
  assert.equal(await reader.getByRole('button', { name: '新增规则', exact: true }).count(), 0)
  await reader.getByRole('button', { name: '刷新规则组' }).waitFor()
  assert.deepEqual(errors, [])
  assert.deepEqual(warnings, [])
  console.log('Rule groups: shared role-style sidebar, selection, search, create/edit/delete, refresh, global tab, responsive layout and permissions verified.')
} finally {
  await browser?.close()
  await new Promise(resolve => server.close(resolve))
}
