import test from 'node:test'
import assert from 'node:assert/strict'
import { createMemoryHistory, createRouter } from 'vue-router'
import { attachFortressLegacyRoutes, buildFortressLegacyRoutes, findMenuBreadcrumb } from '../src/utils/menuNavigation.mjs'

const groups = [
  ['workbench', '运维工作台', ['targets']],
  ['resources', '资源管理', ['assets', 'roles']],
  ['credentials', '账号管理', ['accounts']],
  ['approvals', '审批中心', ['ssh', 'database', 'desktop']],
  ['audit', '运维审计', ['ssh', 'database', 'desktop']]
]
const routes = groups.map(([path, title, pages]) => ({
  path: `/fortress/${path}`, component: 'Layout', meta: { title }, children: pages.map(path => ({ path, name: path, meta: { title: path } }))
}))

test('all ten existing links redirect to their authorized grouped page with query and hash', () => {
  const legacy = buildFortressLegacyRoutes(routes)
  assert.equal(legacy.length, 10)
  for (const route of legacy) {
    assert.equal(route.hidden, true)
    assert.equal(route.name, undefined)
    const result = route.redirect({ query: { page: '2' }, hash: '#events' })
    assert.deepEqual(result.query, { page: '2' })
    assert.equal(result.hash, '#events')
    assert.equal(findMenuBreadcrumb(result.path, routes).length, 2)
  }
  assert.equal(legacy.find(route => route.path === '/fortress/approvals').redirect({}).path, '/fortress/approvals/ssh')
})

test('restricted users gain compatibility only for their own pages', () => {
  const restricted = [routes[0]]
  assert.deepEqual(buildFortressLegacyRoutes(restricted).map(route => route.path), ['/fortress/targets'])
  assert.deepEqual(buildFortressLegacyRoutes([{ path: '/fortress' }]), [])
  assert.deepEqual(buildFortressLegacyRoutes([]), [])
})

test('promoted breadcrumbs have no fortress wrapper and retain hyphens and absolute links', () => {
  const before = JSON.stringify(routes)
  const matched = findMenuBreadcrumb('/fortress/credentials/accounts', routes)
  assert.deepEqual(matched.map(route => route.path), ['/fortress/credentials', '/fortress/credentials/accounts'])
  assert.deepEqual(matched.map(route => route.meta.title), ['账号管理', 'accounts'])
  assert.equal(JSON.stringify(routes), before)
  assert.deepEqual(findMenuBreadcrumb('/fortress/not-authorized', routes), [])
})

test('older three-level menu trees still resolve during a staged upgrade', () => {
  const previous = [{ path: '/fortress', children: groups.map(([path, title, pages]) => ({
    path, meta: { title }, children: pages.map(path => ({ path }))
  })) }]
  assert.equal(findMenuBreadcrumb('/fortress/credentials/accounts', previous).length, 3)
  assert.equal(buildFortressLegacyRoutes(previous).length, 10)
})

test('existing two-level and flattened menu paths still resolve', () => {
  const existing = [{ path: '/system', children: [{ path: 'user', name: 'SysUser' }, { path: 'role/list', name: 'SysRole' }] }]
  assert.deepEqual(findMenuBreadcrumb('/system/user', existing).map(route => route.path), ['/system', '/system/user'])
  assert.equal(findMenuBreadcrumb('/system/role/list', existing).at(-1).name, 'SysRole')
  assert.equal(findMenuBreadcrumb('/index', [{ path: '/', children: [{ path: 'index', name: 'Index' }] }]).at(-1).name, 'Index')
})

test('the actual router resolves a legacy approval link without a duplicate directory path', async () => {
  const directory = { path: '/fortress/approvals', name: 'FortressApprovalCenter', component: {}, redirect: 'noRedirect', children: [
    { path: 'ssh', name: 'FortressApprovals', component: {} }
  ] }
  const attached = attachFortressLegacyRoutes([directory], [directory])
  assert.equal(attached.filter(route => route.path === '/fortress/approvals').length, 1)
  assert.equal(attached[0].name, 'FortressApprovalCenter')
  assert.equal(attached[0].component, directory.component)
  assert.equal(attached[0].children, directory.children)
  assert.equal(directory.redirect, 'noRedirect')
  const router = createRouter({ history: createMemoryHistory(), routes: attached })
  await router.push('/fortress/approvals?session=42#review')
  assert.equal(router.currentRoute.value.fullPath, '/fortress/approvals/ssh?session=42#review')
  assert.equal(router.currentRoute.value.name, 'FortressApprovals')
})

test('users without SSH approval permission receive no SSH legacy redirect', () => {
  const directory = { path: '/fortress/approvals', name: 'FortressApprovalCenter', redirect: 'noRedirect', children: [{ path: 'database' }] }
  const attached = attachFortressLegacyRoutes([directory], [directory])
  assert.equal(attached[0], directory)
  assert.equal(attached[0].redirect, 'noRedirect')
  assert.deepEqual(attached.filter(route => route.hidden).map(route => route.path), ['/fortress/database-approvals'])
})
