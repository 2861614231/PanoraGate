import assert from 'node:assert/strict'
import test from 'node:test'
import { connectionGroups, defaults, preferenceValue, shortcutFromEvent } from '../src/views/fortress/components/hostTerminalState.js'
import { connectionFamily } from '../src/views/fortress/targets/connectionProtocol.js'

test('terminal shortcut capture preserves shell controls and IME input', () => {
  assert.equal(shortcutFromEvent({ key: 'c', ctrlKey: true }), '')
  assert.equal(shortcutFromEvent({ key: 'F', ctrlKey: true, shiftKey: true, isComposing: true }), '')
  assert.equal(shortcutFromEvent({ key: 'F', ctrlKey: true, shiftKey: true }), 'Ctrl+Shift+F')
  assert.equal(shortcutFromEvent({ key: 'S', metaKey: true, shiftKey: true }), 'Meta+Shift+S')
})

test('group tree includes a VNC-only group, counts mixed protocols, and hides unrelated groups', () => {
  const groups = [{ id: 'parent', groupName: '上级' }, { id: 'child', parentId: 'parent', groupName: '下级' },
    { id: 'desktop', parentId: 'parent', groupName: '远程桌面' }, { id: 'hidden', parentId: 'parent', groupName: '无授权' }]
  const tree = connectionGroups(groups, [{ assetGroupId: 'child', protocol: 'ssh' }, { assetGroupId: 'child', protocol: 'mysql' },
    { assetGroupId: 'desktop', protocol: 'vnc' }, { protocol: 'rdp' }])
  assert.deepEqual(tree.map(node => node.id), ['parent', 'ungrouped'])
  assert.equal(tree[0].count, 3)
  assert.deepEqual(tree[0].children.map(node => [node.id, node.count]), [['child', 2], ['desktop', 1]])
  assert.equal(tree[1].count, 1)
})

test('web clients are routed by protocol without falling back to SSH', () => {
  assert.equal(connectionFamily('ssh'), 'ssh')
  for (const protocol of ['mysql', 'postgresql', 'redis']) assert.equal(connectionFamily(protocol), 'database')
  for (const protocol of ['rdp', 'vnc']) assert.equal(connectionFamily(protocol), 'desktop')
  for (const protocol of ['unregistered', 'constructor', undefined]) assert.equal(connectionFamily(protocol), undefined)
})

test('server writes only the changed settings item and keeps intentional falsy values', () => {
  assert.deepEqual(preferenceValue('theme', { ...defaults, theme: 'light' }), { theme: 'light' })
  const interaction = preferenceValue('interaction', { ...defaults, fastScroll: false, scrollback: 0 })
  assert.equal(interaction.fastScroll, false)
  assert.equal(interaction.scrollback, 0)
  assert.equal(Object.hasOwn(interaction, 'theme'), false)
})
