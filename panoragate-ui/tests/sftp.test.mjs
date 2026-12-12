import test from 'node:test'
import assert from 'node:assert/strict'
import { join, parent, validName, formatBytes, breadcrumbs, visibleEntries } from '../src/views/fortress/components/sftp/fileState.js'

test('remote paths stay POSIX on Windows clients and breadcrumbs begin at the grant', () => {
  assert.equal(join('/', '中文目录'), '/中文目录')
  assert.equal(parent('/中文目录'), '/')
  assert.deepEqual(breadcrumbs('/apps/live/logs/2026', '/apps/live').map(c => c.path), ['/apps/live', '/apps/live/logs', '/apps/live/logs/2026'])
  assert.deepEqual(breadcrumbs('/a', '/').map(c => c.path), ['/', '/a'])
  for (const name of ['.', '..', '/', 'a/b', 'a\\b', '.panoragate-123.part', 'x\n', ' ']) assert.equal(validName(name), false)
  assert.equal(validName('配置 文件.conf'), true)
})

test('directory sorting and dotfile filtering do not mutate the server snapshot', () => {
  const data = [{ name: 'z', type: 'FILE' }, { name: 'log', type: 'DIRECTORY' }, { name: '.env', type: 'FILE' }]
  assert.deepEqual(visibleEntries(data, false).map(f => f.name), ['log', 'z'])
  assert.equal(visibleEntries(data, true).length, 3)
  assert.equal(data[0].name, 'z')
  assert.equal(formatBytes(1073741824), '1.0 GiB')
})
