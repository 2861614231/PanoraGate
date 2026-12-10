export function accountRowsForFilter(rows, protocol, keyword) {
  const search = keyword.trim().toLowerCase()
  return rows.filter(row => (protocol === 'all' || row.protocol === protocol) && row.account.toLowerCase().includes(search))
}

export function endpointsForAccountCreation(endpoints, preferredProtocol) {
  return [...endpoints].sort((left, right) => {
    const priority = entry => (entry.enabled ? 0 : 2) + (entry.protocol === preferredProtocol ? 0 : 1)
    return priority(left) - priority(right)
  })
}

export function accountEndpointLabel(entry) {
  const address = entry.defaultIp || ''
  const host = address.includes(':') ? `[${address}]` : address
  const port = entry.overridePort || entry.sourcePort
  return `${entry.componentName} · ${host ? `${host}:` : '端口 '}${port}${entry.enabled ? '' : '（停用）'}`
}

// These are configuration states, not live reachability or credential health checks.
export function accountEntryState(asset, endpoint) {
  if (!endpoint) return { state: 'unknown', label: '入口未知' }
  if (asset?.enabled === false || endpoint.enabled === false) return { state: 'disabled', label: '停用' }
  if (asset?.enabled === true && endpoint.enabled === true) return { state: 'enabled', label: '启用' }
  return { state: 'unknown', label: '入口未知' }
}
