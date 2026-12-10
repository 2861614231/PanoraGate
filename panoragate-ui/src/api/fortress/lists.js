import request from '@/utils/request'
export const loginApprovals = params => request({ url: '/fortress/lists/approvals', params })
export const myTargetConnectionPasses = (endpointId, ipId) => loginApprovals({ scope: 'mine', endpointId, ipId, status: 'APPROVED', pageSize: 100 })
export const auditSessions = params => request({ url: '/fortress/lists/sessions', params })
export const commandApprovals = params => request({ url: '/fortress/lists/commands', params })
