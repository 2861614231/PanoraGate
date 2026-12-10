import test from 'node:test'
import assert from 'node:assert/strict'
import { buildGroupTree, descendants, groupPaths } from '../src/views/fortress/assets/hostGroups.js'

const groups = [
  { id: 'child', parentId: 'root', groupName: '生产' },
  { id: 'root', parentId: null, groupName: '华东' },
  { id: 'sub', parentId: 'child', groupName: '数据库' },
  { id: 'other', parentId: null, groupName: '华南' }
]

test('parent filtering includes descendants but not sibling groups', () => {
  assert.deepEqual([...descendants(groups, 'root')], ['root', 'child', 'sub'])
  assert.deepEqual([...descendants(groups, 'child')], ['child', 'sub'])
})

test('tree and paths are independent of parent row order', () => {
  assert.deepEqual(buildGroupTree(groups).map(node => node.id), ['root', 'other'])
  assert.equal(groupPaths(groups).get('sub'), '华东 / 生产 / 数据库')
})
