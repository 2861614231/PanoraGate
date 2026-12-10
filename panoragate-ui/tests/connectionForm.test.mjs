import assert from 'node:assert/strict'
import test from 'node:test'
import { ref } from 'vue'
import { protocolChoices, targetForProtocol, useConnectionCredentials } from '../src/views/fortress/targets/connectionForm.js'

const account = { id: 'managed-user', account: 'operator', passwordConfigured: true }
const passwordless = { id: 'named-user', account: 'reader', passwordConfigured: false }

test('lists each authorized protocol once and preserves the current IP when switching', () => {
  const entries = [
    { protocol: 'ssh', fortressAssetIpId: 'main' },
    { protocol: 'rdp', fortressAssetIpId: 'alternate' },
    { protocol: 'rdp', fortressAssetIpId: 'main' }
  ]
  assert.deepEqual(protocolChoices(entries), ['ssh', 'rdp'])
  assert.equal(targetForProtocol(entries, 'rdp', 'main'), entries[2])
  assert.equal(targetForProtocol(entries, 'ssh', 'alternate'), entries[0])
  assert.equal(targetForProtocol(entries, 'vnc', 'main'), undefined)
})

test('switching from password input to a stored account clears the password and submits only its ID', () => {
  const form = useConnectionCredentials(ref({ protocol: 'ssh', manualLogin: false }), ref([account, passwordless]))
  form.selectLogin(passwordless.id)
  form.password.value = 'typed-password'
  form.selectLogin(account.id)
  assert.equal(form.username.value, 'operator')
  assert.equal(form.password.value, '')
  assert.equal(form.passwordEditable.value, false)
  assert.equal(form.manualMode.value, false)
  assert.deepEqual(form.approvalIdentity.value, { accountId: account.id })
  assert.deepEqual(form.connectionIdentity(), { accountId: account.id, approvalId: null })
  form.selectLogin('manual')
  assert.equal(form.connectionIdentity(), null)
})

test('passwordless managed account requires its own typed password but never an editable username', () => {
  const form = useConnectionCredentials(ref({ protocol: 'mysql', manualLogin: false }), ref([passwordless]))
  form.selectDefaultLogin()
  assert.equal(form.username.value, 'reader')
  form.updateUsername('another-user')
  assert.equal(form.username.value, 'reader')
  assert.equal(form.passwordEditable.value, true)
  assert.equal(form.needsDatabase.value, false)
  assert.equal(form.connectionIdentity(), null)
  assert.deepEqual(form.approvalIdentity.value, { accountId: passwordless.id })
  form.selectApproval({ id: 'approved', accountId: passwordless.id })
  form.password.value = 'typed-password'
  assert.deepEqual(form.connectionIdentity(), { accountId: passwordless.id, accountPassword: 'typed-password', approvalId: 'approved' })
})

test('authorized manual login is a separate choice and takes a username, password and database', () => {
  const form = useConnectionCredentials(ref({ protocol: 'mysql', manualLogin: true }), ref([account, passwordless]))
  assert.deepEqual(form.loginOptions.value.map(option => option.id), ['manual', account.id, passwordless.id])
  form.selectLogin('manual')
  form.updateUsername('operator')
  assert.deepEqual(form.approvalIdentity.value, { manualUsername: 'operator' })
  assert.equal(form.connectionIdentity(), null)
  form.password.value = 'typed-password'
  assert.equal(form.connectionIdentity(), null)
  form.database.value = ' sample '
  assert.deepEqual(form.connectionIdentity(), { approvalId: null,
    manualLogin: { username: 'operator', password: 'typed-password', database: 'sample' } })
  form.reset()
  assert.equal(form.username.value, '')
  assert.equal(form.password.value, '')
  assert.equal(form.connectionIdentity(), null)
})

test('manual approval selects the manual identity without carrying a password between accounts', () => {
  const form = useConnectionCredentials(ref({ protocol: 'ssh', manualLogin: true }), ref([account]))
  form.selectLogin('manual')
  form.password.value = 'old-password'
  form.selectApproval({ id: 'approved', accountId: 'manual', accountName: 'approved-user' })
  assert.equal(form.manualMode.value, true)
  assert.equal(form.password.value, '')
  assert.equal(form.connectionIdentity(), null)
  form.password.value = 'new-password'
  assert.equal(form.connectionIdentity().approvalId, 'approved')
  form.updateUsername('another-user')
  assert.equal(form.connectionIdentity().approvalId, null)
})

test('an authorized manual-only VNC entry does not require a username', () => {
  const form = useConnectionCredentials(ref({ protocol: 'vnc', manualLogin: true }), ref([]))
  form.selectDefaultLogin()
  assert.equal(form.manualMode.value, true)
  assert.equal(form.needsUsername.value, false)
  form.password.value = 'typed-password'
  assert.equal(form.canConnect.value, true)
})

test('a single authorized VNC root is preferred to manual login and sends only its account ID', () => {
  const root = { id: 'vnc-root', account: 'root', passwordConfigured: true }
  const form = useConnectionCredentials(ref({ protocol: 'vnc', manualLogin: true }), ref([root]))
  form.selectDefaultLogin()
  assert.equal(form.selectedLogin.value, root.id)
  assert.equal(form.username.value, 'root')
  assert.equal(form.passwordEditable.value, false)
  assert.equal(form.needsAccountPassword.value, false)
  assert.deepEqual(form.connectionIdentity(), { accountId: root.id, approvalId: null })
  form.selectApproval({ id: 'approved-vnc', accountId: root.id })
  assert.deepEqual(form.connectionIdentity(), { accountId: root.id, approvalId: 'approved-vnc' })
})

test('an authorized VNC root without a saved secret only needs the one-time VNC password', () => {
  const form = useConnectionCredentials(ref({ protocol: 'vnc', manualLogin: true }), ref([{ ...passwordless, account: 'root' }]))
  form.selectDefaultLogin()
  form.updateUsername('other')
  assert.equal(form.username.value, 'root')
  assert.equal(form.needsAccountPassword.value, true)
  assert.equal(form.connectionIdentity(), null)
  form.password.value = 'fixture-vnc-password'
  assert.deepEqual(form.connectionIdentity(), { accountId: passwordless.id, approvalId: null, accountPassword: 'fixture-vnc-password' })
})
