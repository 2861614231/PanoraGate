import { approvalTime } from '../login-approvals/approvalState.js'

const passDay = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric' })
const passClock = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' })

export function approvalWindowForHours(hours, startMs = Date.now()) {
  return [new Date(startMs), new Date(startMs + hours * 60 * 60 * 1000)]
}

export function connectionPassPeriod(pass) {
  const end = pass.windowEnd || pass.expiresAt
  if (!pass.windowStart || !end) return `有效至 ${approvalTime(end)}`
  const startDate = new Date(pass.windowStart), endDate = new Date(end)
  if (startDate.toDateString() !== endDate.toDateString()) return `${approvalTime(pass.windowStart)} – ${approvalTime(end)}`
  return `${passDay.format(startDate)} ${passClock.format(startDate)} – ${passClock.format(endDate)}`
}

export function usableConnectionPasses(rows, loginOptions) {
  const accountIds = new Set(loginOptions.map(option => option.id))
  return rows.filter(row => row.effectiveStatus === 'APPROVED' && (row.usageMode === 'window' || !(row.usedCount > 0)) &&
    (row.accountId === '*' ? accountIds.size > 0 : accountIds.has(row.accountId)))
}

export function nextConnectionPass(passes, selectedId) {
  return passes.find(pass => pass.id === selectedId) || (passes.length === 1 ? passes[0] : null)
}
