import assert from 'node:assert/strict'
import test from 'node:test'
import { auditorLabel, changeAuditorSelection, seedAuditorSelection } from '../src/views/fortress/rules/auditorSelection.js'

const first = { userId: 1, userName: 'alpha', nickName: '同名用户' }
const second = { userId: 2, userName: 'beta', nickName: '同名用户' }
const third = { userId: 3, userName: 'gamma' }

test('page selections merge by user ID and removing one page keeps other pages selected', () => {
  const initial = seedAuditorSelection([1], new Map([[1, first]]))
  const withSecondPage = changeAuditorSelection(initial, [second, third], true)
  assert.deepEqual([...withSecondPage.keys()], [1, 2, 3])
  assert.deepEqual([...initial.keys()], [1])
  assert.deepEqual([...changeAuditorSelection(withSecondPage, [second, third], false).keys()], [1])
})

test('unresolved reviewers retain their IDs and can still be removed', () => {
  const initial = seedAuditorSelection([1, 99], new Map([[1, first]]))
  assert.equal(auditorLabel(99, initial.get(99)), '用户 #99')
  assert.equal(auditorLabel(1, initial.get(1)), '同名用户')
  assert.deepEqual([...changeAuditorSelection(initial, [{ userId: 99 }], false).keys()], [1])
})
