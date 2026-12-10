import assert from 'node:assert/strict'
import test from 'node:test'
import { approvalWindowForHours, connectionPassPeriod, nextConnectionPass, usableConnectionPasses } from '../src/views/fortress/targets/connectionPasses.js'
import { approvalTime } from '../src/views/fortress/login-approvals/approvalState.js'
import { approvalHistoryLocation, approvalHistoryParams, approvalHistoryTarget } from '../src/views/fortress/login-approvals/approvalHistory.js'

const loginOptions = [{ id: 'managed' }, { id: 'manual' }]
const pass = (id, fields) => ({ id, accountId: 'managed', effectiveStatus: 'APPROVED', usageMode: 'once', usedCount: 0, ...fields })

test('the approval presets start at the selected instant and add exact hours across midnight', () => {
  const startMs = Date.parse('2026-12-31T23:30:25Z')
  for (const hours of [2, 4, 8, 24, 48]) {
    const [start, end] = approvalWindowForHours(hours, startMs)
    assert.equal(start.getTime(), startMs)
    assert.equal((end - start) / 3_600_000, hours)
  }
  assert.equal(approvalWindowForHours(48, startMs)[1].toISOString(), '2027-01-02T23:30:25.000Z')
})

test('same-day passes show one date and keep seconds; overnight passes show both dates', () => {
  const windowStart = new Date(2026, 11, 3, 17, 54, 9).toISOString()
  const sameDayEnd = new Date(2026, 11, 3, 19, 54, 9).toISOString()
  const overnightEnd = new Date(2026, 11, 4, 0, 54, 9).toISOString()
  assert.match(connectionPassPeriod({ windowStart, windowEnd: sameDayEnd }), /^\S+ 17:54:09 – 19:54:09$/)
  assert.equal(connectionPassPeriod({ windowStart, windowEnd: overnightEnd }), `${approvalTime(windowStart)} – ${approvalTime(overnightEnd)}`)
  assert.equal(connectionPassPeriod({ expiresAt: sameDayEnd }), `有效至 ${approvalTime(sameDayEnd)}`)
})

test('only currently approved passes with an authorized account are available', () => {
  const historical = ['PENDING', 'SCHEDULED', 'REJECTED', 'USED', 'TIMED_OUT', 'EXPIRED', 'CANCELLED']
    .map(status => pass(status, { effectiveStatus: status }))
  const passes = [...historical, pass('managed'), pass('revoked', { accountId: 'removed' }),
    pass('single-used', { usedCount: 1 }), pass('reusable', { usageMode: 'window', usedCount: 4 }),
    pass('manual', { accountId: 'manual' }), pass('any', { accountId: '*' })]
  assert.deepEqual(usableConnectionPasses(passes, loginOptions).map(row => row.id), ['managed', 'reusable', 'manual', 'any'])
  assert.deepEqual(usableConnectionPasses(passes, []), [])
})

test('the sole pass is selected automatically and a refresh keeps the current usable choice', () => {
  const first = pass('first'), second = pass('second')
  assert.equal(nextConnectionPass([], 'first'), null)
  assert.equal(nextConnectionPass([first], null), first)
  assert.equal(nextConnectionPass([first, second], null), null)
  assert.equal(nextConnectionPass([second, first], 'first'), first)
  assert.equal(nextConnectionPass([second], 'first'), second)
})

test('the asset history link requests the current endpoint and IP only for the applicant tab', () => {
  const location = approvalHistoryLocation({ assetName: '主机', ipAddress: '192.0.2.19', fortressEndpointId: 'host-ssh', fortressAssetIpId: 'ip-2' })
  assert.equal(location.path, '/fortress/approvals/logins')
  assert.equal(location.query.assetLabel, '主机 · 192.0.2.19')
  const target = approvalHistoryTarget(location.query)
  assert.deepEqual(approvalHistoryParams({ scope: 'mine', pageNum: 1 }, target),
    { scope: 'mine', pageNum: 1, endpointId: 'host-ssh', ipId: 'ip-2' })
  for (const scope of ['pending', 'log']) assert.deepEqual(approvalHistoryParams({ scope }, target), { scope })
  assert.equal(approvalHistoryTarget({ scope: 'mine', endpointId: 'host-ssh' }), null)
  assert.equal(approvalHistoryTarget({ ...location.query, scope: 'log' }), null)
  assert.equal(approvalHistoryTarget({ ...location.query, ipId: ['ip-2', 'ip-3'] }), null)
})
