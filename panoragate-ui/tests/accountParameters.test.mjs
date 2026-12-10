import assert from 'node:assert/strict'
import test from 'node:test'
import { editableAccountParamFields, initialAccountParams } from '../src/views/fortress/accounts/accountParameters.js'

const tls = { key: 'tlsMode', defaultValue: 'verify-full', options: [{ value: 'verify-full' }, { value: 'disable' }] }
const database = { key: 'database', defaultValue: 0 }
const fields = [tls, database]

test('target TLS is hidden even when adding a Windows managed account', () => {
  assert.deepEqual(editableAccountParamFields(fields, { systemType: 'windows' }), [database])
  assert.deepEqual(editableAccountParamFields(fields, { systemType: 'linux' }), [database])
})

test('if enabled, the target TLS control is limited to new accounts for Windows assets', () => {
  const targetTlsInputEnabled = true
  for (const systemType of ['windows', 'Windows', 'WIN']) {
    assert.deepEqual(editableAccountParamFields(fields, { targetTlsInputEnabled, systemType }), fields)
  }
  assert.deepEqual(editableAccountParamFields(fields, { targetTlsInputEnabled, systemType: 'windows', editing: true }), [database])
  assert.deepEqual(editableAccountParamFields(fields, { targetTlsInputEnabled, systemType: 'linux' }), [database])
  assert.deepEqual(editableAccountParamFields(fields, { targetTlsInputEnabled }), [database])
})

test('new account forms default to disabled TLS only if the protocol supports it', () => {
  assert.deepEqual(initialAccountParams(fields, false), { database: 0, tlsMode: 'disable' })
  const domain = { key: 'domain', defaultValue: null }
  assert.deepEqual(initialAccountParams([domain], false), {})
  assert.deepEqual(initialAccountParams([{ ...tls, options: [{ value: 'verify-full' }] }], false), {})
})

test('editing parameters omits TLS and retains unrelated form defaults', () => {
  assert.deepEqual(initialAccountParams([...fields, { key: 'mode', defaultValue: 'standalone' }], true), {
    database: 0, mode: 'standalone'
  })
})
