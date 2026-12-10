export const WORKBENCH_TERMINAL_MENU = 'FortressWorkbenchTerminal'
export const HOST_TERMINAL_ROUTE = 'FortressHostTerminal'

function resolvePath(parent, path) {
  return ('/' + (path.startsWith('/') ? path : `${parent}/${path}`))
    .replace(/\/+/g, '/').replace(/\/$/, '') || '/'
}

// The sidebar keeps ParentView directories while Vue Router flattens them.
// Resolve from that original tree so breadcrumbs include each directory.
export function findMenuBreadcrumb(path, routes, parent = '') {
  for (const route of routes) {
    const fullPath = resolvePath(parent, route.path)
    const item = { ...route, path: fullPath }
    if (fullPath === path) return [item]
    if (route.children) {
      const children = findMenuBreadcrumb(path, route.children, fullPath)
      if (children.length) return [item, ...children]
    }
  }
  return []
}

const legacyPaths = [
  ['targets', 'workbench/targets'],
  ['assets', 'resources/assets'],
  ['roles', 'resources/roles'],
  ['accounts', 'credentials/accounts'],
  ['approvals', 'approvals/ssh'],
  ['database-approvals', 'approvals/database'],
  ['desktop-approvals', 'approvals/desktop'],
  ['sessions', 'audit/ssh'],
  ['database-sessions', 'audit/database'],
  ['desktop-sessions', 'audit/desktop']
]

// Generate compatibility routes only for pages returned for this user's permissions.
export function buildFortressLegacyRoutes(routes) {
  return legacyPaths.filter(([, target]) => {
    const matched = findMenuBreadcrumb(`/fortress/${target}`, routes)
    return matched.length && !matched[matched.length - 1].children?.length
  }).map(([legacy, target]) => ({
    path: `/fortress/${legacy}`,
    hidden: true,
    redirect: to => ({ path: `/fortress/${target}`, query: to.query, hash: to.hash })
  }))
}

// A promoted directory can occupy an old page URL (notably /fortress/approvals).
// Merge its compatible redirect into that route instead of registering a duplicate path.
export function attachFortressLegacyRoutes(routes, authorizedMenus) {
  const legacy = buildFortressLegacyRoutes(authorizedMenus)
  const redirects = new Map(legacy.map(route => [route.path, route.redirect]))
  const existingPaths = new Set(routes.map(route => route.path))
  return routes.map(route => redirects.has(route.path)
    ? { ...route, redirect: redirects.get(route.path) }
    : route).concat(legacy.filter(route => !existingPaths.has(route.path)))
}
