import { CONTINUATION_PROMPT, databasePrompt, formatDatabaseReply, terminalText } from '../components/databaseTerminal.js'

const columns = 120
const maxCastBytes = 4 * 1024 * 1024
const outputFrame = (milliseconds, text) => JSON.stringify([milliseconds / 1000, 'o', text.replaceAll('\n', '\r\n') + '\r\n']) + '\n'

function commandText(event, protocol) {
  return databasePrompt(protocol) + terminalText(event.commandText).replaceAll('\n', '\n' + CONTINUATION_PROMPT)
}

function resultText(event, protocol) {
  const raw = event.replyText || ''
  if (event.outcome === 'SUCCEEDED') {
    try {
      const reply = JSON.parse(raw)
      if (Array.isArray(reply?.columns) && Array.isArray(reply?.rows) && reply.rows.every(Array.isArray)) {
        const formatted = formatDatabaseReply(reply, protocol, columns)
        return formatted + (event.contentTruncated && !reply.truncated ? '\n[审计记录已截断]' : '')
      }
    } catch { /* Older or truncated records may contain plain text or incomplete JSON. */ }
  }
  const status = event.outcome === 'UNKNOWN' ? '[执行结果未知] ' : event.outcome === 'FAILED' ? '[执行失败] ' : ''
  return status + terminalText(raw || '未记录输出') + (event.contentTruncated ? '\n[审计记录已截断]' : '')
}

// Only committed audit events are replayed. Never interpret database values as terminal controls.
export function databaseReplayCast({ protocol, state, events, limited = false }) {
  if (!Array.isArray(events) || !events.length) throw new Error('此数据库会话没有可回放的命令记录')
  const header = JSON.stringify({ version: 2, width: columns, height: 28 }) + '\n'
  const lines = [header, outputFrame(0, `[${terminalText(protocol?.toUpperCase())} 命令审计回放]`)]
  const encoder = new TextEncoder(), pending = new Set()
  let bytes = encoder.encode(lines.join('')).length, elapsed = 0
  for (const event of events) {
    let text
    if (event.phase === 'ATTEMPT') text = commandText(event, protocol) + (event.contentTruncated ? '\n[审计记录已截断]' : '')
    else if (event.phase === 'RESULT') text = resultText(event, protocol)
    else if (event.phase === 'BLOCKED') {
      text = `${commandText(event, protocol)}\n[未执行] ${terminalText(event.replyText || '命令被拒绝')}` +
        (event.contentTruncated ? '\n[审计记录已截断]' : '')
    } else continue
    // Historical records may share a timestamp; keep their insertion order visible in playback.
    const offset = Number.isFinite(event.offsetMillis) ? event.offsetMillis : 0
    const next = Math.max(elapsed + 200, offset)
    const line = outputFrame(next, text)
    const size = encoder.encode(line).length
    if (bytes + size > maxCastBytes - 512) { limited = true; break }
    lines.push(line)
    bytes += size
    elapsed = next
    if (event.phase === 'ATTEMPT') pending.add(event.id)
    else if (event.phase === 'RESULT') pending.delete(event.attemptId)
  }
  const footer = [state === 'FAILED' ? '[会话失败]' : '[会话已结束]']
  if (limited) footer.unshift('[回放窗口已截断，更多记录请查看命令审计。]')
  else if (pending.size) footer.unshift('[部分命令未记录执行结果。]')
  lines.push(outputFrame(elapsed + 200, footer.join('\n')))
  return new Blob(lines, { type: 'application/x-asciicast' })
}
