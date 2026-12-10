import test from 'node:test'
import assert from 'node:assert/strict'
import { grantableEndpoints, protocolGrantRows } from '../src/views/fortress/roles/protocolGrantRows.js'

const endpoints = [
  { id: 'ssh-main', protocol: 'ssh', sourcePort: 22, enabled: true },
  { id: 'ssh-alt', protocol: 'ssh', sourcePort: 22, overridePort: 2222, enabled: true },
  { id: 'rdp', protocol: 'rdp', sourcePort: 3389, enabled: true }
]
const grants = [
  { endpointId: 'ssh-main', protocol: 'ssh', accountId: 'root-main', account: 'root', assetIpId: 'first-ip' },
  { endpointId: 'ssh-main', protocol: 'ssh', accountId: 'root-main', account: 'root', assetIpId: 'second-ip' },
  { endpointId: 'rdp', protocol: 'rdp', accountId: null }
]
const catalog = new Map([
  ['ssh-main', [{ id: 'root-main', account: 'root' }, { id: 'operator', account: 'operator' }]],
  ['ssh-alt', [{ id: 'root-alt', account: 'root' }]]
])

test('each protocol has one row and the same account on multiple IPs has one tag', () => {
  const rows = protocolGrantRows(grants, endpoints, catalog)
  assert.deepEqual(rows.map(row => row.protocol), ['ssh', 'rdp'])
  assert.deepEqual(rows[0].tags.map(tag => [tag.name, tag.granted, tag.endpointId, tag.entry]), [
    ['operator', false, 'ssh-main', '22'],
    ['root', true, 'ssh-main', '22'],
    ['root', false, 'ssh-alt', '2222']
  ])
  assert.deepEqual(rows[1].tags.map(tag => [tag.name, tag.accountId, tag.granted]), [['手动输入账号密码', null, true]])
})

test('a revoked account remains available to be re-granted and respects protocol filters', () => {
  const [row] = protocolGrantRows(grants.filter(grant => grant.endpointId !== 'ssh-main'), endpoints, catalog, 'ssh')
  assert.equal(row.protocol, 'ssh')
  assert.equal(row.tags.find(tag => tag.accountId === 'root-main').granted, false)
  assert.equal(protocolGrantRows(grants, endpoints, catalog, 'ssh').length, 1)
})

test('without a catalog the rows still show existing grants', () => {
  const rows = protocolGrantRows(grants)
  assert.deepEqual(rows.map(row => row.tags[0].name), ['root', '手动输入账号密码'])
  assert.equal(rows[0].tags[0].endpointId, 'ssh-main')
})

test('new account options are loaded only for active hosts, IPs, and endpoints', () => {
  const asset = { enabled: true, ips: [{ enabled: true }], endpoints: [...endpoints, { id: 'stale', enabled: true, sourceStatus: 'MISSING' }] }
  assert.deepEqual(grantableEndpoints(asset), endpoints)
  assert.deepEqual(grantableEndpoints({ ...asset, ips: [{ enabled: false }] }), [])
  assert.deepEqual(grantableEndpoints({ ...asset, enabled: false }), [])
})

test('editable entries offer manual login even without a managed account catalog', () => {
  const entries = endpoints.map(endpoint => ({ ...endpoint, manualLoginAvailable: true }))
  const [ssh, rdp] = protocolGrantRows(grants, entries)
  const manualTags = ssh.tags.filter(tag => tag.accountId === null)
  assert.deepEqual(manualTags.map(tag => [tag.endpointId, tag.entry, tag.granted]), [
    ['ssh-main', '22', false],
    ['ssh-alt', '2222', false]
  ])
  assert.equal(rdp.tags.length, 1)
  assert.equal(rdp.tags[0].granted, true)
})

test('revoking manual login leaves the option available without adding options to inactive entries', () => {
  const entries = [{ ...endpoints[0], manualLoginAvailable: true }, endpoints[1]]
  const [ssh] = protocolGrantRows(grants.slice(0, 2), entries)
  assert.deepEqual(ssh.tags.filter(tag => tag.accountId === null).map(tag => [tag.endpointId, tag.granted]), [['ssh-main', false]])
})

test('granting or revoking an account does not move its tag', () => {
  const [before] = protocolGrantRows(grants, endpoints, catalog, 'ssh')
  const [after] = protocolGrantRows([], endpoints, catalog, 'ssh')
  assert.deepEqual(before.tags.map(tag => tag.key), after.tags.map(tag => tag.key))
  assert.equal(after.tags.find(tag => tag.accountId === 'root-main').granted, false)
})
