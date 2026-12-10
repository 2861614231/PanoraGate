import test from 'node:test'
import assert from 'node:assert/strict'
import {systemTypeOptions, systemTypeLabel, preserveSystemType, canSaveSystemType} from '../src/views/fortress/assets/systemTypes.js'

const rows = [
  {dictValue:'linux',dictLabel:'Linux',dictSort:10,status:'0'},
  {dictValue:'windows',dictLabel:'Windows',dictSort:20,status:'0'}
]
const options = systemTypeOptions(rows)

test('system types use database labels, sorting and enabled state', () => {
  const custom = systemTypeOptions([...rows.map(row => ({...row,dictLabel:row.dictValue==='linux'?'服务器系统':'桌面系统',dictSort:-row.dictSort})), {dictValue:'disabled',dictLabel:'已停用',status:'1'}, {...rows[0],dictSort:99}])
  assert.deepEqual(custom,[{value:'windows',label:'桌面系统'},{value:'linux',label:'服务器系统'}])
  assert.deepEqual(systemTypeOptions([]),[])
  assert.deepEqual(systemTypeOptions(null),[])
})

test('legacy Linux/Windows aliases use dictionary labels without changing their stored values', () => {
  for (const value of ['Linux','LINUX','liunx']) assert.equal(systemTypeLabel(options,value),'Linux')
  for (const value of ['Windows','win','WIN']) assert.equal(systemTypeLabel(options,value),'Windows')
  assert.equal(preserveSystemType(options,'win').at(-1).value,'win')
  assert.equal(preserveSystemType(options,'win').at(-1).disabled,true)
  assert.equal(systemTypeLabel(options,'custom-old'),'custom-old')
  assert.equal(systemTypeLabel(options,''),'未设置系统类型')
})

test('disabled or deleted stored values survive editing but are not available to new assets', () => {
  const disabled = systemTypeOptions([{...rows[0],status:'1'},rows[1]])
  assert.deepEqual(disabled,[{value:'windows',label:'Windows'}])
  assert.equal(preserveSystemType(disabled,'linux').at(-1).value,'linux')
  assert.equal(canSaveSystemType(disabled,'linux','linux'),true)
  assert.equal(canSaveSystemType(disabled,'linux',''),false)
  assert.equal(canSaveSystemType(disabled,'custom','linux'),false)
  assert.equal(canSaveSystemType(disabled,'windows','linux'),true)
  assert.equal(canSaveSystemType(disabled,'','linux'),true)
})

test('empty dictionaries never insert a frontend Linux/Windows fallback', () => {
  assert.deepEqual(preserveSystemType([],''),[])
  assert.deepEqual(preserveSystemType([],'win'),[{value:'win',label:'win（历史值或已停用）',disabled:true}])
  assert.equal(canSaveSystemType([],'windows',''),false)
  assert.equal(systemTypeLabel([], 'Linux'), 'Linux')
})
