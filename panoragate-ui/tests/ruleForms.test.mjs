import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { defaultContent, parseContent, buildContent, contentSummary, MAX_SPECIAL_CHARS_LENGTH, selectSpecialChar } from '../src/views/fortress/rules/ruleContent.js'
import { dictionaryOptions, dictionaryTypes } from '../src/views/fortress/rules/ruleCatalog.js'

const fixture = JSON.parse(fs.readFileSync(new URL('./fixtures/ruleDictionaries.json', import.meta.url)))
const catalog = Object.fromEntries(Object.entries(dictionaryTypes).map(([key, type]) => [key, dictionaryOptions(key, fixture[type])]))

const build = (type, value, global = false) => JSON.parse(buildContent(type, value, global))

test('command modes and multiple protocols round-trip without changing pattern text', () => {
  for (const type of ['COMMAND_BLACKLIST', 'COMMAND_WHITELIST', 'COMMAND_APPROVAL']) {
    const input = { patterns: ['rm -rf /', '^SELECT\\s+.*$', "echo 'a,b'"], matchMode: 'contains', protocols: ['ssh', 'mysql'], extraOption: 'kept' }
    if (type === 'COMMAND_APPROVAL') Object.assign(input, { auditorIds: [3, 8], timeoutMinutes: 10 })
    assert.deepEqual(build(type, parseContent(type, JSON.stringify(input))), input)
  }
})

test('all protocols is represented by omission, while an explicit subset survives editing', () => {
  const form = parseContent('COMMAND_BLACKLIST', '{"patterns":["DROP"],"matchMode":"prefix"}')
  assert.deepEqual(form.protocols, [])
  assert.equal(Object.hasOwn(build('COMMAND_BLACKLIST', form), 'protocols'), false)
  form.protocols = ['postgresql', 'redis', 'redis']
  assert.deepEqual(build('COMMAND_BLACKLIST', form).protocols, ['postgresql', 'redis'])
})

test('empty commands, oversized content and unsupported protocols cannot be submitted', () => {
  const form = defaultContent('COMMAND_BLACKLIST')
  assert.throws(() => buildContent('COMMAND_BLACKLIST', form), /至少一条/)
  form.patterns = ['x'.repeat(2049)]
  assert.throws(() => buildContent('COMMAND_BLACKLIST', form), /2048/)
  form.patterns = ['DROP']; form.protocols = ['rdp']
  assert.throws(() => buildContent('COMMAND_BLACKLIST', form), /支持的命令协议/)
  form.protocols = ['mysql']; form.patterns = Array.from({length: 10}, (_, i) => 'x'.repeat(1000) + i)
  assert.throws(() => buildContent('COMMAND_BLACKLIST', form), /过长/)
})

test('simple Java regular expressions remain intact and complex backtracking is blocked', () => {
  const form = { ...defaultContent('COMMAND_BLACKLIST'), matchMode: 'regex', patterns: ['^DROP\\s+TABLE'] }
  assert.equal(build('COMMAND_BLACKLIST', form).patterns[0], '^DROP\\s+TABLE')
  for (const pattern of ['(a+)+', '(?=DROP)', '(a)\\1']) {
    form.patterns = [pattern]
    assert.throws(() => buildContent('COMMAND_BLACKLIST', form), /简单正则/)
  }
})

test('approval rules require real user selections, while global approval defers to role rules', () => {
  for (const type of ['SESSION_APPROVAL', 'COMMAND_APPROVAL']) {
    const form = defaultContent(type)
    if (type === 'COMMAND_APPROVAL') form.patterns = ['shutdown']
    assert.throws(() => buildContent(type, form), /审核人/)
    assert.equal(Object.hasOwn(build(type, form, true), 'auditorIds'), false)
    form.auditorIds = [2, 4, 2]
    assert.deepEqual(build(type, form).auditorIds, [2, 4])
    form.timeoutMinutes = 0
    assert.throws(() => buildContent(type, form), /审批超时/)
  }
})

test('multiple date ranges retain mode, zone and previously stored extra properties', () => {
  const original = { mode: 'allow', dates: [{from: '2026-12-01', to: '2026-12-02'}, {from: '2027-01-01', to: '2027-01-02'}], zoneId: 'UTC', protocols: ['rdp', 'vnc'] }
  assert.deepEqual(build('DATE', parseContent('DATE', JSON.stringify(original))), original)
  const form = defaultContent('DATE')
  assert.throws(() => buildContent('DATE', form), /日期/)
  form.dateRanges = [['2026-12-02', '2026-12-01']]
  assert.throws(() => buildContent('DATE', form), /日期/)
})

test('weekdays are validated and sorted, and time ranges preserve overnight and seconds', () => {
  const cycle = defaultContent('CYCLE'); cycle.weekDays = [7, 1, 7]
  assert.deepEqual(build('CYCLE', cycle).weekDays, [1, 7])
  cycle.weekDays = []; assert.throws(() => buildContent('CYCLE', cycle), /星期/)
  const original = { ranges: [['22:30:15', '06:10:30'], ['09:00', '10:00']], zoneId: 'Asia/Shanghai' }
  const form = parseContent('TIME', JSON.stringify(original))
  assert.deepEqual(build('TIME', form).ranges, [['22:30:15', '06:10:30'], ['09:00:00', '10:00:00']])
  form.timeRanges.push(['', '']); assert.throws(() => buildContent('TIME', form), /时间/)
})

test('password policies preserve existing values without strengthening them', () => {
  const form = parseContent('PASS', '{"minLength":8,"validDays":90,"historyCount":3}')
  const value = JSON.parse(buildContent('PASS', form))
  assert.equal(value.minLength, 8); assert.equal(value.minSpecial, 0)
  assert.equal(value.validDays, 90); assert.equal(value.historyCount, 3)
  const newForm = defaultContent('PASS')
  assert.ok(JSON.parse(buildContent('PASS', newForm)).specialChars.length)
  newForm.specialChars = ''; assert.throws(() => buildContent('PASS', newForm), /特殊字符/)
})

test('password character shortcuts add and remove only the chosen character', () => {
  const form = parseContent('PASS', '{"specialChars":"!、!"}')
  form.specialChars = selectSpecialChar(form.specialChars, '@', true)
  form.specialChars = selectSpecialChar(form.specialChars, '@', true)
  assert.equal(form.specialChars, '!、!@')
  form.specialChars = selectSpecialChar(form.specialChars, '!', false)
  assert.equal(build('PASS', form).specialChars, '、@')

  const full = '、'.repeat(MAX_SPECIAL_CHARS_LENGTH - 1) + '@'
  assert.equal(selectSpecialChar(full, '!', true), full)
  assert.equal(selectSpecialChar(full, '@', false).length, MAX_SPECIAL_CHARS_LENGTH - 1)
})

test('malformed existing rules are not silently replaced, summaries show human-readable values', () => {
  assert.throws(() => parseContent('DATE', '{broken'), /损坏/)
  assert.throws(() => parseContent('DATE', '[]'), /无效/)
  assert.match(contentSummary('COMMAND_WHITELIST', '{"matchMode":"prefix","patterns":["ls"],"protocols":["ssh"]}', false, catalog), /SSH · 前缀匹配 · ls/)
  assert.match(contentSummary('CYCLE', '{"weekDays":[1,5]}', false, catalog), /周一、周五/)
  assert.equal(contentSummary('DATE', 'broken'), '规则内容异常')
})
