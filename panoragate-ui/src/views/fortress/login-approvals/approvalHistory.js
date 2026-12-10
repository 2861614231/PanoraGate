const historyPath = '/fortress/approvals/logins'

export function approvalHistoryLocation(target) {
  return { path: historyPath, query: { scope: 'mine', endpointId: target.fortressEndpointId, ipId: target.fortressAssetIpId,
    assetLabel: target.assetName === target.ipAddress ? target.assetName : `${target.assetName} · ${target.ipAddress}` } }
}

export function approvalHistoryTarget(query) {
  const validId = value => typeof value === 'string' && value.trim() && value.length <= 36
  if (query.scope !== 'mine' || !validId(query.endpointId) || !validId(query.ipId)) return null
  return { endpointId: query.endpointId, ipId: query.ipId }
}

export function approvalHistoryParams(params, target) {
  return params.scope === 'mine' && target ? { ...params, ...target } : params
}
