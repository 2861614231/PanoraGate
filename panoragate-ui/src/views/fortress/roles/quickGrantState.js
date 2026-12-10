export function isLastHostGrant(grants, tag) {
  return tag.granted && grants.length > 0 && grants.every(grant =>
    grant.endpointId === tag.endpointId && (grant.accountId ?? null) === tag.accountId)
}

export function keepVisibleHostRows(groups, retainedHosts, order) {
  const rows = new Map(groups)
  for (const [key, host] of retainedHosts) {
    if (!rows.has(key)) rows.set(key, { ...host, accountCount: 0, grantCount: 0 })
  }
  return [...rows.values()].sort((first, second) =>
    (order.get(first.assetKey) ?? order.size) - (order.get(second.assetKey) ?? order.size))
}
