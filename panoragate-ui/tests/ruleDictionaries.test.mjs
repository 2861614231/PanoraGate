import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import { dictionaryTypes, dictionaryOptions, preserveSelected, commandOptions, preferredValue } from '../src/views/fortress/rules/ruleCatalog.js'
import { typeLabel, contentSummary, parseContent, buildContent } from '../src/views/fortress/rules/ruleContent.js'

const row = (value, label = value, dictSort = 0, status = '0') => ({ dictValue: value, dictLabel: label, dictSort, status })

test('dictionary labels and sort order apply, while disabled/unknown capabilities cannot be selected', () => {
  assert.deepEqual(dictionaryOptions('protocolOptions', [row('mysql','数据库',30),row('ssh','主机',10),row('redis','已禁用',0,'1'),row('rdp','远程桌面',0),row('ssh','重复',40)]), [{value:'ssh',label:'主机'},{value:'mysql',label:'数据库'}])
  assert.deepEqual(dictionaryOptions('ruleTypes', [row('NEW_ENGINE'),row('PASS','密码策略'),row('DATE','自定义日期规则')]), [{value:'PASS',label:'密码策略'},{value:'DATE',label:'自定义日期规则'}])
})

test('command template labels differ from actual command values and remain protocol/category specific', () => {
  const catalog = {
    ssh_common: dictionaryOptions('ssh_common', [row('du -sh','查看目录大小'),row('obsolete','旧命令',0,'1')]),
    ssh_danger: dictionaryOptions('ssh_danger', [row('shutdown','关机')]),
    mysql_common: dictionaryOptions('mysql_common', [row('SELECT 1','测试查询')])
  }
  assert.deepEqual(commandOptions(catalog,['ssh'],'COMMAND_WHITELIST'), [{value:'du -sh',label:'查看目录大小'}])
  assert.equal(commandOptions(catalog,['ssh'],'COMMAND_APPROVAL')[0].value, 'shutdown')
  assert.equal(commandOptions(catalog,['mysql'],'COMMAND_WHITELIST')[0].value, 'SELECT 1')
  assert.deepEqual(commandOptions(catalog,['ssh','mysql'],'COMMAND_WHITELIST'), [])
})

test('missing or empty dictionaries do not resurrect hardcoded options or templates', () => {
  assert.deepEqual(dictionaryOptions('protocolOptions'), [])
  assert.deepEqual(dictionaryOptions('matchOptions', null), [])
  assert.deepEqual(commandOptions({},['ssh'],'COMMAND_WHITELIST'), [])
  assert.equal(preferredValue([], 'contains'), '')
  assert.equal(typeLabel('PASS'), 'PASS')
})

test('disabled stored selections are displayed and round-trip without broadening the rule', () => {
  const raw = '{"patterns":["DROP"],"protocols":["ssh"],"matchMode":"prefix","extraFlag":true}'
  const form = parseContent('COMMAND_BLACKLIST',raw)
  const options = preserveSelected([{value:'mysql',label:'MySQL'}],form.protocols)
  assert.deepEqual(options[1], {value:'ssh',label:'ssh（已停用或未配置）',disabled:true})
  assert.deepEqual(JSON.parse(buildContent('COMMAND_BLACKLIST', form)), JSON.parse(raw))
  assert.deepEqual(preserveSelected([], []), [])
})

test('weekdays retain numeric values and disabled dates/match modes retain their codes', () => {
  assert.deepEqual(dictionaryOptions('weekOptions',[row('1','星期一'),row('8')]), [{value:1,label:'星期一'}])
  assert.equal(preserveSelected([], 'deny')[0].value, 'deny')
  assert.equal(preserveSelected([], 'prefix')[0].disabled, true)
  assert.deepEqual(dictionaryOptions('specialCharOptions',[row('!'),row('bad')]), [{value:'!',label:'!'}])
})

test('list summaries use the same dictionary labels as editors, with raw-value fallback', () => {
  const catalog = {protocolOptions:[{value:'ssh',label:'主机终端'}],matchOptions:[{value:'prefix',label:'起始匹配'}],weekOptions:[{value:1,label:'星期一'}],dateModeOptions:[{value:'deny',label:'禁止维护'}]}
  assert.equal(contentSummary('COMMAND_BLACKLIST','{"protocols":["ssh"],"matchMode":"prefix","patterns":["rm"]}',false,catalog),'主机终端 · 起始匹配 · rm')
  assert.equal(contentSummary('CYCLE','{"weekDays":[1,7]}',false,catalog),'允许登录 · 星期一、7')
  assert.match(contentSummary('DATE','{"mode":"deny","dates":[]}',false,catalog),/^禁止维护/)
  assert.throws(() => buildContent('NEW_ENGINE',{}), /支持的规则类型/)
})

test('seed fixtures cover all fifteen dictionary types without enabled duplicate values', () => {
  const fixtures = JSON.parse(fs.readFileSync(new URL('./fixtures/ruleDictionaries.json', import.meta.url)))
  assert.equal(Object.keys(dictionaryTypes).length, 15)
  assert.deepEqual(Object.values(dictionaryTypes).sort(), Object.keys(fixtures).sort())
  for (const [key,type] of Object.entries(dictionaryTypes)) {
    const normalized = dictionaryOptions(key, fixtures[type])
    assert.ok(normalized.length > 0, type)
    assert.equal(normalized.length, fixtures[type].length, type)
  }
})
