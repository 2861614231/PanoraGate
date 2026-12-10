import assert from 'node:assert/strict'
import test from 'node:test'
import { openConnectionWindow, receiveConnection } from '../src/views/fortress/targets/connectionWindow.js'

function mockWindow(testContext, open) {
  globalThis.window = { open }
  testContext.after(() => { delete globalThis.window })
}

test('hands the confirmed connection to a normal new tab once without putting credentials in the URL', async context => {
  const launch = { payload: { endpointId: 'ssh-entry', ipId: 'host-ip', protocol: 'ssh', approvalId: 'approval',
    manualLogin: { username: 'test-user', password: 'test-password' } } }
  let openedWith, url, openerAtNavigation, received
  const tab = { opener: {}, location: { replace(href) {
    url = new URL(href, 'https://fixture.test')
    openerAtNavigation = tab.opener
    received = receiveConnection(url.hash)
  } } }
  mockWindow(context, (...args) => { openedWith = args; return tab })

  assert.equal(openConnectionWindow(hash => `/fortress/asset-connection?endpointId=ssh-entry&ipId=host-ip${hash}`, launch), true)
  assert.deepEqual(await received, launch)
  assert.deepEqual(openedWith, ['', '_blank'])
  assert.equal(openerAtNavigation, null)
  assert.match(url.hash, /^#connect-[a-f0-9]{32}$/)
  for (const value of ['test-user', 'test-password', 'approval']) assert.ok(!url.href.includes(value))
  assert.equal(await receiveConnection(url.hash, 20), null)
})

test('reports a blocked window without leaving a launch available', async context => {
  let launchHash
  mockWindow(context, () => null)
  const opened = openConnectionWindow(hash => { launchHash = hash; return `/fortress/asset-connection${hash}` }, { payload: {} })
  assert.equal(opened, false)
  assert.equal(await receiveConnection(launchHash, 20), null)
})

test('ignores an ordinary asset link without a launch hash', async () => {
  assert.equal(await receiveConnection(undefined), null)
  assert.equal(await receiveConnection('#unrelated'), null)
})
