import test from 'node:test'
import assert from 'node:assert/strict'
import { isLastHostGrant, keepVisibleHostRows } from '../src/views/fortress/roles/quickGrantState.js'

test('revoking one tag can remove multiple legacy IP grants and requires confirmation if they are the last', () => {
  const tag = { granted: true, endpointId: 'ssh', accountId: 'root' }
  const legacy = [{ ...tag, assetIpId: 'ip1' }, { ...tag, assetIpId: 'ip2' }]
  assert.equal(isLastHostGrant(legacy, tag), true)
  assert.equal(isLastHostGrant(legacy, { ...tag, granted: false }), false)
  assert.equal(isLastHostGrant([...legacy, { endpointId: 'ssh', accountId: null }], tag), false)
  assert.equal(isLastHostGrant([...legacy, { endpointId: 'rdp', accountId: 'another-account' }], tag), false)
  assert.equal(isLastHostGrant([{ endpointId: 'ssh' }], { ...tag, accountId: null }), true)
})

test('revoking the last matching grant keeps the same host at the same position with zero counts', () => {
  const first = { assetKey: 'host1', accountCount: 1, grantCount: 1, protocols: ['ssh'] }
  const second = { assetKey: 'host2', accountCount: 2, grantCount: 2, protocols: ['rdp'] }
  const order = new Map([['host1', 0], ['host2', 1]])
  const retained = new Map([['host1', first]])
  assert.deepEqual(keepVisibleHostRows(new Map([['host2', second]]), retained, order), [
    { ...first, accountCount: 0, grantCount: 0 }, second
  ])
  assert.deepEqual(keepVisibleHostRows(new Map([['host2', second], ['host1', first]]), retained, order), [first, second])
  assert.deepEqual(keepVisibleHostRows(new Map([['host2', second]]), new Map(), order), [second])
})
