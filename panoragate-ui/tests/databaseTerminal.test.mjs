import assert from 'node:assert/strict'
import { test } from 'node:test'
import { COMMAND_LIMIT, DatabaseCommandLine, databasePrompt, formatDatabaseReply,
  hasSqlTerminator, renderDatabaseDraft, terminalText } from '../src/views/fortress/components/databaseTerminal.js'

const paste = text => '\x1b[200~' + text + '\x1b[201~'

test('SQL Enter only submits when it finds a statement terminator outside quotes and comments', () => {
  for (const sql of ["SELECT 'a;'", "SELECT 'a'';b'", 'SELECT 1 -- ;', 'SELECT /* ; */ 1', 'SELECT "a;"', 'SELECT `a;`']) {
    assert.equal(hasSqlTerminator(sql), false, sql)
  }
  for (const sql of ["SELECT 'a;';", 'SELECT /* ; */\n  1;', 'SELECT 1; -- tail', 'SELECT 1; SELECT 2;']) {
    assert.equal(hasSqlTerminator(sql), true, sql)
  }
})

test('a bracketed paste remains editable, retains newlines and never interprets pasted control sequences', () => {
  const line = new DatabaseCommandLine()
  assert.equal(line.edit(paste("SELECT\r\n '中文🙂';\r")), 'edited')
  assert.equal(line.text, "SELECT\n '中文🙂';\n")
  assert.equal(line.edit(paste('\x1b[2J')), 'ignored')
  assert.equal(line.edit(paste('x'.repeat(COMMAND_LIMIT))), 'limit')
  line.edit('\x1b[D')
  line.edit('\x7f')
  assert.equal(line.text, "SELECT\n '中文🙂'\n")
  assert.match(renderDatabaseDraft(databasePrompt('mysql'), line, 30), /mysql> SELECT↵ '中文🙂'/)
})

test('cursor editing handles Unicode, and command recall can return to the unfinished draft', () => {
  const line = new DatabaseCommandLine()
  line.reset('SELECT 1;')
  line.reset('SELECT 2;')
  line.edit('中e\u0301🙂')
  line.edit('\x1b[D')
  line.edit('\x7f')
  assert.equal(line.text, '中🙂')
  line.edit('\x1b[A')
  assert.equal(line.text, 'SELECT 2;')
  line.edit('\x1b[A')
  assert.equal(line.text, 'SELECT 1;')
  line.edit('\x1b[B')
  line.edit('\x1b[B')
  assert.equal(line.text, '中🙂')
  line.edit('\x1b[3~')
  assert.equal(line.text, '中')
})

test('results render tables or vertical rows, show limits, and cannot inject terminal control codes', () => {
  const reply = { columns: ['名称', 'value'], rows: [['中文', null], ['x\ny', '\x1b[2J']], affectedRows: -1, truncated: true }
  const wide = formatDatabaseReply(reply, 'mysql', 80)
  assert.match(wide, /\| 中文 +\| NULL +\|/)
  assert.match(wide, /x\\ny/)
  assert.match(wide, /\\x1b\[2J/)
  assert.match(wide, /2 行\n结果已截断/)
  assert.doesNotMatch(wide, /[\x1b\x9b]/)
  assert.match(formatDatabaseReply(reply, 'postgresql', 12), /名称: 中文\nvalue: NULL/)
  assert.equal(formatDatabaseReply({ columns: ['结果'], rows: [['PONG']] }, 'redis', 80), 'PONG')
  assert.equal(terminalText('a\r\nb\tc\x9b'), 'a\nb\\tc\\x9b')
})
