<template>
  <div class="database-console terminal-console">
    <div v-if="showStatus || preferences.toolbarActions.length" class="console-toolbar">
      <span v-if="address" class="console-address">IP: {{ address }}</span>
      <div class="console-actions">
        <AButton v-if="preferences.toolbarActions.includes('search')" type="text" size="mini" title="搜索输出" aria-label="搜索输出" @click="openSearch">
          <IconSearch /><span v-if="labelActions" class="console-action-label">搜索输出</span>
        </AButton>
        <AButton v-if="preferences.toolbarActions.includes('disconnect')" type="text" size="mini" title="断开连接" aria-label="断开连接"
          :disabled="!ready" @click="disconnect()">
          <IconPoweroff /><span v-if="labelActions" class="console-action-label">断开连接</span>
        </AButton>
      </div>
      <span v-if="showStatus" class="console-status" :class="{ connected: ready }" role="status"
        :title="sessionId ? `会话 ${sessionId}` : status">{{ running ? '正在执行…' : status }}</span>
    </div>
    <form v-if="searchOpen" class="terminal-search" @submit.prevent="findNext" @keydown.esc.prevent="closeSearch">
      <AInput ref="searchInput" v-model="searchQuery" size="small" allow-clear aria-label="搜索终端输出" placeholder="搜索终端输出" />
      <AButton size="small" :disabled="!searchQuery" @click="findPrevious">上一处</AButton>
      <AButton size="small" html-type="submit" :disabled="!searchQuery">下一处</AButton>
      <AButton size="small" @click="closeSearch">关闭</AButton>
      <span v-if="notFound" role="status">未找到匹配内容</span>
    </form>
    <div ref="screen" class="terminal-screen" :style="{ background: theme.background }" />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import { SearchAddon } from '@xterm/addon-search'
import { Unicode11Addon } from '@xterm/addon-unicode11'
import { Button as AButton, Input as AInput } from '@arco-design/web-vue'
import { IconPoweroff, IconSearch } from '@arco-design/web-vue/es/icon'
import '@xterm/xterm/css/xterm.css'
import { openDatabase, executeDatabase, closeDatabase } from '@/api/fortress/database'
import { defaults, displayOptions, interactionOptions, shortcutFromEvent, themes } from './hostTerminalState.js'
import { BRACKETED_PASTE, COMMAND_LIMIT, CONTINUATION_PROMPT, ERASE_LINE, DatabaseCommandLine,
  databasePrompt, formatDatabaseReply, hasSqlTerminator, renderDatabaseDraft, terminalText } from './databaseTerminal.js'

const props = defineProps({ connection: { type: Object, required: true }, address: String,
  preferences: { type: Object, required: true }, active: Boolean, labelActions: Boolean })
const emit = defineEmits(['credentials-sent', 'shortcut'])
const screen = ref(), running = ref(false), sessionId = ref(''), status = ref('正在连接目标数据库…')
const searchInput = ref(), searchOpen = ref(false), searchQuery = ref(''), notFound = ref(false)
const ready = computed(() => !!sessionId.value)
const showStatus = computed(() => props.preferences.showStatus || !ready.value || running.value)
const theme = computed(() => themes[props.preferences.theme] || themes.dark)
const protocol = computed(() => props.connection.protocol)
const line = new DatabaseCommandLine()
let terminal, fit, search, observer, resizeFrame, disposed = false, continuation = '', approvedRetry

function prompt() { return continuation ? CONTINUATION_PROMPT : databasePrompt(protocol.value) }
function log(text) { terminal.writeln(terminalText(text)) }
function renderPrompt() {
  if (ready.value && !running.value) terminal.write(renderDatabaseDraft(prompt(), line, terminal.cols))
}
function note(text) {
  terminal.write(ERASE_LINE)
  log(text)
  renderPrompt()
}
function echoInput() {
  terminal.writeln(ERASE_LINE + prompt() + terminalText(line.text).replaceAll('\n', '\n' + CONTINUATION_PROMPT))
}
function focus() { if (props.active && !searchOpen.value) terminal?.focus() }
function resize() {
  resizeFrame = undefined
  if (disposed || !props.active || !screen.value?.clientWidth || !screen.value?.clientHeight) return
  fit.fit()
  renderPrompt()
}
function requestResize() {
  if (resizeFrame === undefined) resizeFrame = requestAnimationFrame(resize)
}
function applyPreferences() {
  const options = Object.fromEntries([...displayOptions, ...interactionOptions].map(key => [key, props.preferences[key] ?? defaults[key]]))
  const { label, ...palette } = theme.value
  terminal.options = { ...options, theme: palette, altClickMovesCursor: false,
    fastScrollModifier: props.preferences.fastScroll ? 'alt' : 'none' }
  terminal.unicode.activeVersion = props.preferences.enableUnicode ? '11' : '6'
}

async function connect() {
  log('正在连接目标数据库…')
  try {
    const request = openDatabase({ ...props.connection })
    emit('credentials-sent')
    const { data } = await request
    if (!data?.id) throw new Error('服务端未返回数据库会话')
    if (disposed) { await closeDatabase(data.id, true); return }
    sessionId.value = data.id
    status.value = `${protocol.value.toUpperCase()} 已连接`
    log('操作将写入审计。每次仅执行一条命令；空闲 10 分钟或连接满 1 小时后需重新连接。')
    log(protocol.value === 'redis' ? '按回车执行；超大响应会关闭会话。'
      : '以分号结束后按回车，未结束则继续输入；查询最多返回 200 行、50 列。')
    log('↑/↓ 查看历史，Ctrl+C 取消当前输入，exit 断开连接。')
    renderPrompt()
    focus()
  } catch (error) {
    if (disposed) return
    status.value = '数据库连接失败'
    log(error?.message || '请关闭窗口并检查账号、授权、审批和 TLS 配置。')
  }
}

async function disconnect(message = '连接已关闭，请重新打开会话。') {
  const id = sessionId.value
  if (!id) return
  const wasRunning = running.value
  sessionId.value = ''
  running.value = false
  approvedRetry = undefined
  continuation = ''
  line.reset()
  if (!disposed) {
    status.value = '已断开'
    note(message)
    if (wasRunning) log('如有写操作正在执行，请在目标侧核实是否生效。')
  }
  try { await closeDatabase(id, true) }
  catch {
    if (!disposed) log('关闭请求未确认，服务端会按会话有效期清理。')
  }
}

async function execute(command) {
  const id = sessionId.value
  const approvalId = approvedRetry?.command === command ? approvedRetry.id : undefined
  if (approvalId) approvedRetry = undefined
  running.value = true
  try {
    const { data } = await executeDatabase(id, command, approvalId)
    if (sessionId.value !== id) return
    if (data?.id && data.status) {
      if (data.status === 'APPROVED') {
        approvedRetry = { id: data.id, command }
        log(`命令审批 ${data.id} 已通过。请用 ↑ 召回原命令，再按回车执行。`)
      } else if (data.status === 'PENDING') {
        log(`命令未执行：等待审批 ${data.id}。审批后请重新提交原命令。`)
      } else log(`命令未执行：审批 ${data.id}（${data.status}）。`)
    } else {
      if (!Array.isArray(data?.columns) || !Array.isArray(data?.rows)) throw new Error('服务端未返回有效的执行结果')
      terminal.writeln(formatDatabaseReply(data, protocol.value, terminal.cols))
    }
  } catch (error) {
    if (sessionId.value !== id) return
    const code = Number(error?.status || error?.response?.status)
    if ([400, 403, 409].includes(code)) log(error?.message || '命令未执行。')
    else {
      // The outcome of an interrupted write is unknown. Do not resend the command.
      running.value = false
      if (code === 410) void disconnect('会话已结束，请重新连接。')
      else if (code === 502 && error?.message) void disconnect(error.message)
      else void disconnect(`${error?.message || '执行未正常完成'}\n连接已关闭；写操作是否生效请在目标侧核实。`)
    }
  } finally {
    if (sessionId.value === id) {
      running.value = false
      renderPrompt()
    }
  }
}

function submit() {
  const command = (continuation + line.text).trim()
  const shouldExit = !continuation && /^(quit|exit);?$/i.test(command)
  const moreSql = command && !shouldExit && protocol.value !== 'redis' && !hasSqlTerminator(command)
  if (moreSql && continuation.length + line.text.length >= COMMAND_LIMIT) {
    note(`命令最多 ${COMMAND_LIMIT} 字符。请修改输入，或按 Ctrl+C 清除。`)
    return
  }
  echoInput()
  if (moreSql) {
    continuation += line.text + '\n'
    line.reset()
    renderPrompt()
    return
  }
  continuation = ''
  line.reset(shouldExit ? undefined : command)
  if (shouldExit) void disconnect()
  else if (command) void execute(command)
  else renderPrompt()
}
function handleData(data) {
  if (!props.active || !ready.value || running.value) return
  if (data === '\r' || data === '\n') submit()
  else if (data === '\x03') {
    continuation = ''
    line.reset()
    note('^C')
  } else {
    const result = line.edit(data, COMMAND_LIMIT - continuation.length, !continuation)
    if (result === 'edited') renderPrompt()
    else if (result === 'limit') note(`命令最多 ${COMMAND_LIMIT} 字符。`)
  }
}

async function openSearch() { searchOpen.value = true; await nextTick(); searchInput.value?.focus() }
function closeSearch() { searchOpen.value = false; notFound.value = false; search.clearDecorations(); focus() }
function findNext() { if (searchQuery.value) notFound.value = !search.findNext(searchQuery.value) }
function findPrevious() { if (searchQuery.value) notFound.value = !search.findPrevious(searchQuery.value) }
watch(searchQuery, () => { notFound.value = false; search?.clearDecorations() })
watch(() => props.preferences, () => { if (terminal) { applyPreferences(); requestResize() } }, { deep: true })
watch(() => props.active, async active => {
  if (!active) return
  await nextTick()
  if (disposed) return
  requestResize()
  focus()
})

onMounted(() => {
  terminal = new Terminal({ allowProposedApi: true, convertEol: true })
  fit = new FitAddon(); search = new SearchAddon()
  terminal.loadAddon(fit); terminal.loadAddon(search); terminal.loadAddon(new Unicode11Addon())
  applyPreferences()
  terminal.open(screen.value)
  terminal.textarea?.setAttribute('aria-label', '数据库命令行')
  terminal.write(BRACKETED_PASTE)
  resize()
  observer = new ResizeObserver(requestResize); observer.observe(screen.value)
  terminal.onData(handleData)
  terminal.onSelectionChange(() => {
    if (!props.active || !props.preferences.selectionChangeCopy || !terminal.hasSelection()) return
    const selection = terminal.getSelection()
    const text = props.preferences.copyAutoTrim ? selection.split('\n').map(value => value.trimEnd()).join('\n') : selection
    navigator.clipboard?.writeText(text).catch(() => {})
  })
  terminal.attachCustomKeyEventHandler(event => {
    if (!props.active || event.type !== 'keydown') return true
    if (event.ctrlKey && !event.altKey && event.key.toLowerCase() === 'c' && terminal.hasSelection()) return false
    if (!props.preferences.shortcutsEnabled) return true
    const shortcut = shortcutFromEvent(event)
    const action = shortcut && Object.keys(props.preferences.shortcuts).find(key => props.preferences.shortcuts[key] === shortcut)
    if (action !== 'search' && action !== 'fullscreen') return true
    event.preventDefault()
    if (!event.repeat) {
      if (action === 'search') openSearch()
      else emit('shortcut', action)
    }
    return false
  })
  void connect()
})
onBeforeUnmount(() => {
  disposed = true
  observer?.disconnect()
  if (resizeFrame !== undefined) cancelAnimationFrame(resizeFrame)
  void disconnect()
  terminal?.dispose()
})
</script>

<style scoped src="./terminalConsole.css"></style>
