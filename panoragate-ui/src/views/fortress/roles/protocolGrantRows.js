const isActive = item => item?.enabled && (!item.sourceStatus || item.sourceStatus === 'ACTIVE')
const manualLoginLabel = '手动输入账号密码'

export function grantableEndpoints(asset) {
  if (!isActive(asset) || !asset.ips?.some(isActive)) return []
  return (asset.endpoints || []).filter(isActive)
}

export function protocolGrantRows(grants, endpoints = [], accountsByEndpoint = new Map(), protocolFilter = '') {
  const ports = new Map(endpoints.map(endpoint => [endpoint.id, {
    ...endpoint,
    tags: new Map(endpoint.manualLoginAvailable ? [[null, { accountId: null, name: manualLoginLabel, granted: false }]] : [])
  }]))
  for (const grant of grants) {
    if (!ports.has(grant.endpointId)) ports.set(grant.endpointId, { id: grant.endpointId, protocol: grant.protocol, tags: new Map() })
    const endpoint = ports.get(grant.endpointId)
    const accountId = grant.accountId ?? null
    endpoint.tags.set(accountId, { accountId, name: grant.account ?? manualLoginLabel, granted: true })
  }

  const protocols = new Map()
  for (const endpoint of ports.values()) {
    if (protocolFilter && endpoint.protocol !== protocolFilter) continue
    for (const account of accountsByEndpoint.get(endpoint.id) || []) {
      if (!endpoint.tags.has(account.id)) endpoint.tags.set(account.id, { accountId: account.id, name: account.account, granted: false })
    }
    if (!protocols.has(endpoint.protocol)) protocols.set(endpoint.protocol, [])
    protocols.get(endpoint.protocol).push(endpoint)
  }

  return [...protocols].map(([protocol, entries]) => ({
    protocol,
    tags: entries.flatMap((endpoint, index) => {
      const port = endpoint.overridePort ?? endpoint.sourcePort
      const entry = port == null
        ? `入口 ${index + 1}`
        : entries.filter(item => (item.overridePort ?? item.sourcePort) === port).length > 1
          ? `${port} · 入口 ${index + 1}` : String(port)
      return [...endpoint.tags.values()].sort((first, second) => {
        if (first.accountId === null) return -1
        if (second.accountId === null) return 1
        return first.name.localeCompare(second.name) || first.accountId.localeCompare(second.accountId)
      }).map(tag => ({
        ...tag, endpointId: endpoint.id, key: `${endpoint.id}:${tag.accountId ?? ''}`,
        entry: entries.length > 1 ? entry : ''
      }))
    })
  }))
}
