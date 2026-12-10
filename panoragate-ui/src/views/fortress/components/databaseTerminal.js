import stringWidth from 'string-width'

export const COMMAND_LIMIT = 16384
export const ERASE_LINE = '\r\x1b[2K'
export const CONTINUATION_PROMPT = '    -> '
export const BRACKETED_PASTE = '\x1b[?2004h'

const prompts = { mysql: 'mysql> ', postgresql: 'postgres=# ', redis: 'redis> ' }
const pasteStart = '\x1b[200~', pasteEnd = '\x1b[201~'
const segmenter = typeof Intl.Segmenter === 'function' ? new Intl.Segmenter() : undefined

export const databasePrompt = protocol => prompts[protocol] || 'db> '

// Only decides when to submit the draft. Single-statement validation remains on the server.
export function hasSqlTerminator(text) {
  let quote = ''
  for (let i = 0; i < text.length; i++) {
    const c = text[i], next = text[i + 1]
    if (quote) {
      if (c === quote) {
        if (next === quote) i++
        else quote = ''
      }
    } else if (c === ';') return true
    else if (c === "'" || c === '"' || c === '`') quote = c
    else if (c === '-' && next === '-') {
      i = text.indexOf('\n', i + 2)
      if (i < 0) return false
    } else if (c === '/' && next === '*') {
      const end = text.indexOf('*/', i + 2)
      if (end < 0) return false
      i = end + 1
    }
  }
  return false
}

export class DatabaseCommandLine {
  text = ''
  cursor = 0
  history = []
  historyIndex = 0
  savedDraft = null

  reset(command) {
    if (command && this.history.at(-1) !== command) {
      this.history.push(command)
      if (this.history.length > 50) this.history.shift()
    }
    this.text = ''
    this.cursor = 0
    this.historyIndex = this.history.length
    this.savedDraft = null
  }

  recall(direction) {
    const next = this.historyIndex + direction
    if (next < 0 || next > this.history.length) return
    if (this.historyIndex === this.history.length) this.savedDraft = { text: this.text, cursor: this.cursor }
    this.historyIndex = next
    if (next === this.history.length) Object.assign(this, this.savedDraft)
    else {
      this.text = this.history[next]
      this.cursor = this.text.length
    }
  }

  edit(data, limit = COMMAND_LIMIT, allowHistory = true) {
    switch (data) {
      case '\x1b[A': if (allowHistory) this.recall(-1); break
      case '\x1b[B': if (allowHistory) this.recall(1); break
      case '\x1b[D': this.cursor = this.previous(); break
      case '\x1b[C': this.cursor = this.next(); break
      case '\x1b[H': case '\x01': this.cursor = 0; break
      case '\x1b[F': case '\x05': this.cursor = this.text.length; break
      case '\x08': case '\x7f': {
        const start = this.previous()
        this.text = this.text.slice(0, start) + this.text.slice(this.cursor)
        this.cursor = start
        break
      }
      case '\x1b[3~': this.text = this.text.slice(0, this.cursor) + this.text.slice(this.next()); break
      default: {
        const pasted = data.startsWith(pasteStart) && data.endsWith(pasteEnd)
        const text = pasted ? data.slice(pasteStart.length, -pasteEnd.length).replace(/\r\n?/g, '\n') : data
        if (!text || /[\x00-\x08\x0b-\x1f\x7f-\x9f]/.test(text) || (!pasted && /[\t\n]/.test(text))) return 'ignored'
        if (text.length + this.text.length > limit) return 'limit'
        this.text = this.text.slice(0, this.cursor) + text + this.text.slice(this.cursor)
        this.cursor += text.length
      }
    }
    return 'edited'
  }

  previous() {
    if (!this.cursor) return 0
    return segmenter?.segment(this.text).containing(this.cursor - 1).index
      ?? this.cursor - (/^[\udc00-\udfff]$/.test(this.text[this.cursor - 1]) && this.cursor > 1 ? 2 : 1)
  }

  next() {
    if (this.cursor === this.text.length) return this.cursor
    const part = segmenter?.segment(this.text).containing(this.cursor)
    return part ? part.index + part.segment.length : this.cursor + (this.text.codePointAt(this.cursor) > 0xffff ? 2 : 1)
  }
}

// Keep the editable draft on one terminal row so editing and resizing cannot overwrite scrollback.
// The cell estimate is conservative; xterm saves and restores the actual caret position.
export function renderDatabaseDraft(prompt, { text, cursor }, cols) {
  const prefix = cols > prompt.length + 3 ? prompt : cols >= 5 ? '> ' : ''
  const preview = value => Array.from(value.replace(/\n/g, '↵').replace(/\t/g, '⇥'))
  const before = preview(text.slice(0, cursor)), after = preview(text.slice(cursor))
  const cells = char => char.codePointAt(0) < 128 ? 1 : 2
  let budget = Math.max(0, cols - prefix.length - 3)
  const minRight = Math.min(4, after.length, Math.floor(budget / 3))
  const left = [], right = []
  while (before.length && cells(before.at(-1)) <= budget - minRight) {
    budget -= cells(before.at(-1))
    left.push(before.pop())
  }
  for (const char of after) {
    if (cells(char) > budget) break
    budget -= cells(char)
    right.push(char)
  }
  return ERASE_LINE + '\x1b[?7l' + prefix + (before.length && cols > 3 ? '<' : '') + left.reverse().join('') +
    '\x1b7' + right.join('') + (right.length < after.length && cols > 3 ? '>' : '') + '\x1b8\x1b[?7h'
}

// Database values and error messages are text, not terminal escape sequences.
export function terminalText(value) {
  return String(value ?? '').replace(/\r\n/g, '\n').replace(/[\x00-\x09\x0b-\x1f\x7f-\x9f]/g, c => {
    if (c === '\t') return '\\t'
    if (c === '\r') return '\\r'
    return '\\x' + c.charCodeAt(0).toString(16).padStart(2, '0')
  })
}

export function formatDatabaseReply(reply, protocol, cols) {
  const { columns, rows, affectedRows, truncated, message } = reply
  const output = []
  if (protocol === 'redis' && rows.length) output.push(terminalText(rows[0][0]))
  else if (columns.length) {
    const cell = value => value === null ? 'NULL' : terminalText(value).replace(/\n/g, '\\n')
    const labels = columns.map(cell), cells = rows.map(row => labels.map((_, i) => cell(row[i])))
    const widths = labels.map((label, i) => cells.reduce((width, row) => Math.max(width, stringWidth(row[i])), stringWidth(label)))
    if (widths.reduce((total, width) => total + width + 3, 1) < cols) {
      const border = '+' + widths.map(width => '-'.repeat(width + 2)).join('+') + '+'
      const rowText = row => '| ' + row.map((value, i) => value + ' '.repeat(widths[i] - stringWidth(value))).join(' | ') + ' |'
      output.push(border, rowText(labels), border, ...cells.map(rowText))
      if (cells.length) output.push(border)
    } else if (cells.length) {
      // Preserve every cell when the result is too wide for a horizontal table.
      for (const [index, row] of cells.entries()) {
        output.push(`--- 第 ${index + 1} 行 ---`, ...labels.map((label, i) => `${label}: ${row[i]}`))
      }
    } else output.push(labels.join(' | '))
    output.push(`${rows.length} 行`)
  } else output.push(terminalText(message || '命令完成') + (affectedRows >= 0 ? ` · 影响 ${affectedRows} 行` : ''))
  if (truncated) output.push('结果已截断，请使用 WHERE、LIMIT 或分页缩小查询范围。')
  return output.join('\n')
}
