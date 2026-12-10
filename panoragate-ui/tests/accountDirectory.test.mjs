import assert from 'node:assert/strict'
import test from 'node:test'
import { accountEntryState, accountEndpointLabel, accountRowsForFilter, endpointsForAccountCreation } from '../src/views/fortress/accounts/accountDirectory.js'

test('search is scoped to supplied accounts and can combine with a protocol filter', () => {
  const accounts = [{ id: 'first', account: 'Operator', protocol: 'ssh' }, { id: 'second', account: 'operator', protocol: 'rdp' }, { id: 'third', account: 'reader', protocol: 'ssh' }]
  assert.deepEqual(accountRowsForFilter(accounts, 'all', ' OPERA '), accounts.slice(0, 2))
  assert.deepEqual(accountRowsForFilter(accounts, 'ssh', 'operator'), [accounts[0]])
  assert.deepEqual(accountRowsForFilter(accounts, 'all', ''), accounts)
})

test('entry labels distinguish ports and preserve the stopped state', () => {
  assert.equal(accountEndpointLabel({ componentName: 'SSH', defaultIp: '2001:db8::1', overridePort: 2222, sourcePort: 22, enabled: false }), 'SSH · [2001:db8::1]:2222（停用）')
  assert.equal(accountEndpointLabel({ componentName: 'SSH', defaultIp: '192.0.2.1', sourcePort: 22, enabled: true }), 'SSH · 192.0.2.1:22')
})

test('creation prefers active entries and then the selected protocol without dropping choices', () => {
  const endpoints = [{ id: 'stopped-ssh', protocol: 'ssh', enabled: false }, { id: 'rdp', protocol: 'rdp', enabled: true }, { id: 'ssh', protocol: 'ssh', enabled: true }]
  assert.deepEqual(endpointsForAccountCreation(endpoints, 'ssh').map(item => item.id), ['ssh', 'rdp', 'stopped-ssh'])
  assert.equal(endpoints[0].id, 'stopped-ssh')
})

test('entry status reflects configuration without presuming credential or host health', () => {
  assert.equal(accountEntryState({ enabled: true }, { enabled: true }).state, 'enabled')
  assert.equal(accountEntryState({ enabled: true }, { enabled: false }).state, 'disabled')
  assert.equal(accountEntryState({ enabled: false }, { enabled: true }).state, 'disabled')
  assert.equal(accountEntryState({ enabled: true }, {}).state, 'unknown')
  assert.equal(accountEntryState({ enabled: true }, undefined).state, 'unknown')
})
