import assert from 'node:assert/strict'
import { test } from 'node:test'
import { databaseReplayCast } from '../src/views/fortress/audit/databaseReplay.js'

async function framesOf(data) {
  const blob = databaseReplayCast(data)
  const [header, ...frames] = (await blob.text()).trimEnd().split('\n').map(line => JSON.parse(line))
  return { blob, header, frames }
}
const attempt = (id, commandText, offsetMillis = 0) => ({ id, phase: 'ATTEMPT', commandText, offsetMillis })
const result = (attemptId, replyText, offsetMillis, outcome = 'SUCCEEDED') => ({ attemptId, phase: 'RESULT', replyText, offsetMillis, outcome })

test('builds a timed cast with SQL prompt, query results, and rejected commands', async () => {
  const { header, frames } = await framesOf({ protocol: 'mysql', state: 'CLOSED', events: [
    attempt('1', 'SELECT\n 1;'), result('1', JSON.stringify({ columns: ['答案'], rows: [['一']], affectedRows: -1 }), 500),
    { phase: 'BLOCKED', commandText: 'SELECT 2;', replyText: '规则拒绝', offsetMillis: 1000 }
  ] })
  assert.equal(header.version, 2)
  assert.deepEqual(frames.map(frame => frame[0]), [0, 0.2, 0.5, 1, 1.2])
  assert.match(frames[1][2], /mysql> SELECT\r\n    ->  1;/)
  assert.match(frames[2][2], /\| 一 +\|/)
  assert.match(frames[3][2], /mysql> SELECT 2;\r\n\[未执行\] 规则拒绝/)
  assert.doesNotMatch(frames.at(-1)[2], /未记录执行结果/)
})

test('handles Redis output, partial historical results and strips embedded terminal escapes', async () => {
  const { frames } = await framesOf({ protocol: 'redis', state: 'FAILED', events: [
    attempt('1', 'GET sample'), result('1', JSON.stringify({ columns: ['结果'], rows: [['大\x1b[2J\x9b']], affectedRows: -1 }), 0),
    attempt('2', 'GET other', 0), { ...result('2', '{"rows":[', 0, 'UNKNOWN'), contentTruncated: true },
    attempt('3', 'GET missing', 0)
  ] })
  assert.match(frames[1][2], /redis> GET sample/)
  assert.match(frames[2][2], /大\\x1b\[2J\\x9b/)
  assert.match(frames[4][2], /执行结果未知.*\r\n\[审计记录已截断\]/)
  assert.match(frames.at(-1)[2], /未记录执行结果.*\r\n\[会话失败\]/)
  assert.doesNotMatch(frames.map(frame => frame[2]).join(''), /[\x1b\x9b]/)
  assert.ok(frames.every((frame, i) => i === 0 || frame[0] > frames[i - 1][0]))
})

test('bounded replay tells the reviewer to consult command audit for the remainder', async () => {
  const { frames } = await framesOf({ protocol: 'postgresql', state: 'CLOSED', limited: true, events: [attempt('1', 'SELECT 1;')] })
  assert.match(frames[1][2], /postgres=# SELECT 1;/)
  assert.match(frames.at(-1)[2], /回放窗口已截断.*命令审计/)
  assert.doesNotMatch(frames.at(-1)[2], /未记录执行结果/)
  assert.throws(() => databaseReplayCast({ protocol: 'mysql', events: [] }), /没有可回放/)
})
