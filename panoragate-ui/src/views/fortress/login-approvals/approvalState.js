export const loginApprovalStates = {
  PENDING: '待审批', APPROVED: '已批准', SCHEDULED: '未开始', REJECTED: '已拒绝',
  USED: '已使用', TIMED_OUT: '审批超时', EXPIRED: '已过期', CANCELLED: '已撤销'
}

export const approvalTime = value => value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
export const authorizationPeriod = row => row.windowStart
  ? `${approvalTime(row.windowStart)} 至 ${approvalTime(row.windowEnd)}` : approvalTime(row.expiresAt)
