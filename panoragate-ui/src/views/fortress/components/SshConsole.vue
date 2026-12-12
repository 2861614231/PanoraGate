<template>
  <div class="ssh-console terminal-console">
    <div v-if="showStatus || ready || preferences.toolbarActions.length" class="console-toolbar">
      <span v-if="address" class="console-address">IP: {{ address }}</span>
      <div class="console-actions">
        <AButton v-if="ready && !filesOnly" type="text" size="mini" title="SFTP 文件管理" aria-label="文件管理"
          :aria-pressed="filesOpen" @click="filesOpen = !filesOpen; filesMounted = true">
          <IconFolder /><span class="console-action-label">文件管理</span>
        </AButton>
        <AButton v-if="!filesOnly && preferences.toolbarActions.includes('search')" type="text" size="mini" title="搜索输出" aria-label="搜索输出" @click="openSearch">
          <IconSearch /><span v-if="labelActions" class="console-action-label">搜索输出</span>
        </AButton>
        <AButton v-if="filesOnly || preferences.toolbarActions.includes('disconnect')" type="text" size="mini" title="断开连接" aria-label="断开连接"
          :disabled="!connecting && !ready" @click="disconnect">
          <IconPoweroff /><span v-if="labelActions" class="console-action-label">断开连接</span>
        </AButton>
      </div>
      <span v-if="showStatus" class="console-status" :class="{ connected: ready }" :title="sessionId ? `会话 ${sessionId}` : status">{{ status }}</span>
    </div>
    <form v-if="searchOpen" class="terminal-search" @submit.prevent="findNext" @keydown.esc.prevent="closeSearch">
      <AInput ref="searchInput" v-model="searchQuery" size="small" allow-clear aria-label="搜索终端输出" placeholder="搜索终端输出" />
      <AButton size="small" :disabled="!searchQuery" @click="findPrevious">上一处</AButton>
      <AButton size="small" html-type="submit" :disabled="!searchQuery">下一处</AButton>
      <AButton size="small" @click="closeSearch">关闭</AButton>
      <span v-if="notFound" role="status">未找到匹配内容</span>
    </form>
    <div class="ssh-body">
      <SftpPanel v-if="ready && filesMounted" v-show="filesOpen" ref="filePanel" :session-id="sessionId" :standalone="filesOnly"
        @collapse="filesOpen = false" />
      <div v-if="!filesOnly" ref="screen" class="ssh-screen terminal-screen" :style="{ background: theme.background }" />
    </div>
  </div>
</template>
<script setup>
import { computed, nextTick, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import { SearchAddon } from '@xterm/addon-search'
import { Unicode11Addon } from '@xterm/addon-unicode11'
import { Button as AButton, Input as AInput } from '@arco-design/web-vue'
import SftpPanel from './sftp/SftpPanel.vue'
import { IconPoweroff, IconSearch, IconFolder } from '@arco-design/web-vue/es/icon'
import '@xterm/xterm/css/xterm.css'
import { sshTicket } from '@/api/fortress/ssh'
import { saveAs } from 'file-saver'
import { defaults, displayOptions, interactionOptions, shortcutFromEvent, themes } from './hostTerminalState.js'
const props = defineProps({ connection: { type: Object, required: true }, address: String, preferences: { type: Object, required: true }, active: Boolean, labelActions: Boolean })
const emit = defineEmits(['credentials-sent', 'shortcut'])
const filesOnly = props.connection.filesOnly === true
const filesOpen = ref(filesOnly), filesMounted = ref(filesOnly), filePanel = ref()
const screen = ref(), ready = ref(false), connecting = ref(true), status = ref('连接中'), sessionId = ref('')
const searchInput = ref(), searchOpen = ref(false), searchQuery = ref(''), notFound = ref(false)
const theme = computed(() => themes[props.preferences.theme] || themes.dark)
const showStatus = computed(() => props.preferences.showStatus || !ready.value)
const readyForCapture = computed(() => !filesOnly && !!sessionId.value)
let terminal, fit, search, observer, socket, disposed = false, cancelled = false, pendingOutput = 0, resizeTimer
function send(message) {
  if (socket?.readyState !== WebSocket.OPEN) return
  if (socket.bufferedAmount > 1024 * 1024) { status.value = '网络拥塞，连接已断开'; stop(); return }
  socket.send(JSON.stringify(message))
}
function resize() {
  if (!terminal || disposed || !props.active || !screen.value?.clientWidth || !screen.value?.clientHeight) return
  const dimensions = fit.proposeDimensions()
  if (!dimensions || !Number.isFinite(dimensions.cols) || !Number.isFinite(dimensions.rows)) return
  const columns = Math.min(500, Math.max(2, dimensions.cols))
  const rows = Math.min(200, Math.max(2, dimensions.rows))
  if (terminal.cols !== columns || terminal.rows !== rows) terminal.resize(columns, rows)
}
function stop() { cancelled = true; connecting.value = false; ready.value = false; if (socket) { if (socket.readyState === WebSocket.OPEN && socket.bufferedAmount <= 1024 * 1024) socket.send(JSON.stringify({ type: 'close' })); socket.close(); socket = undefined } }
function confirmClose() { return !filePanel.value?.busy || window.confirm('还有未完成的文件传输，确定断开并取消传输吗？') }
function disconnect() { if (!confirmClose()) return; status.value = '已断开'; stop() }
function applyPreferences() {
  if (!terminal) return
  const options = Object.fromEntries([...displayOptions, ...interactionOptions].map(key => [key, props.preferences[key] ?? defaults[key]]))
  const { label, ...palette } = theme.value
  terminal.options = { ...options, theme: palette, fastScrollModifier: props.preferences.fastScroll ? 'alt' : 'none' }
  terminal.unicode.activeVersion = props.preferences.enableUnicode ? '11' : '6'
}
function useSnippet(command, execute) {
  if (filesOnly || !props.active || !ready.value || socket?.readyState !== WebSocket.OPEN || !terminal) return false
  terminal.paste(command)
  if (execute && ready.value && !/[\r\n]$/.test(command)) terminal.input('\r', true)
  terminal.focus()
  return true
}
async function capture() {
  const { default: html2canvas } = await import('html2canvas')
  if (disposed || !props.active || !readyForCapture.value || !terminal?.element?.clientWidth) return
  const canvas = await html2canvas(terminal.element, { backgroundColor: theme.value.background, logging: false })
  const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/png'))
  if (!blob) throw new Error('PNG encoding failed')
  saveAs(blob, `terminal-${Date.now()}.png`)
}
function focus() { if (props.active && !searchOpen.value) terminal?.focus() }
defineExpose({ ready, readyForCapture, useSnippet, capture, focus, confirmClose })
async function openSearch() { searchOpen.value = true; await nextTick(); searchInput.value?.focus() }
function closeSearch() { searchOpen.value = false; notFound.value = false; search?.clearDecorations(); terminal?.focus() }
function findNext() { if (searchQuery.value) notFound.value = !search.findNext(searchQuery.value) }
function findPrevious() { if (searchQuery.value) notFound.value = !search.findPrevious(searchQuery.value) }
watch(searchQuery, () => { notFound.value = false; search?.clearDecorations() })
watch(() => [...displayOptions, ...interactionOptions, 'theme', 'enableUnicode', 'fastScroll'].map(key => props.preferences[key]), async () => {
  applyPreferences(); await nextTick(); resize()
})
watch(() => props.active, async active => {
  if (!active) return
  await nextTick(); resize()
  if (ready.value && !searchOpen.value) terminal?.focus()
})
function initTerminal() {
  terminal = new Terminal({ allowProposedApi: true, scrollback: 3000, convertEol: false })
  fit = new FitAddon(); search = new SearchAddon()
  terminal.loadAddon(fit); terminal.loadAddon(search); terminal.loadAddon(new Unicode11Addon())
  applyPreferences()
  terminal.open(screen.value); resize()
  observer = new ResizeObserver(() => { clearTimeout(resizeTimer); resizeTimer = setTimeout(resize, 150) }); observer.observe(screen.value)
  terminal.onData(data => { if (ready.value) send({ type: 'input', data }) })
  terminal.onResize(({ cols, rows }) => { if (ready.value) send({ type: 'resize', columns: cols, rows }) })
  terminal.onSelectionChange(() => {
    if (!props.active || !props.preferences.selectionChangeCopy || !terminal.hasSelection()) return
    const selection = terminal.getSelection()
    const text = props.preferences.copyAutoTrim ? selection.split('\n').map(line => line.trimEnd()).join('\n') : selection
    navigator.clipboard?.writeText(text).catch(() => {})
  })
  terminal.attachCustomKeyEventHandler(event => {
    if (!props.active || !props.preferences.shortcutsEnabled || event.type !== 'keydown') return true
    const shortcut = shortcutFromEvent(event)
    const action = shortcut && Object.keys(props.preferences.shortcuts).find(key => props.preferences.shortcuts[key] === shortcut)
    if (!action) return true
    event.preventDefault()
    if (!event.repeat) {
      if (action === 'search') openSearch()
      else emit('shortcut', action)
    }
    return false
  })
}
onMounted(async () => {
  if (!filesOnly) initTerminal()
  try {
    const initialSize = { columns: terminal?.cols ?? 80, rows: terminal?.rows ?? 24 }
    const request = sshTicket({ ...props.connection, ...initialSize })
    emit('credentials-sent')
    const { data } = await request
    if (disposed || cancelled) return
    const base = import.meta.env.VITE_APP_BASE_API.replace(/\/$/, '')
    const url = new URL(`${base}/fortress/ssh/ws`, window.location.origin); url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
    socket = new WebSocket(url, ['panoragate', `ticket.${data.ticket}`])
    socket.onmessage = event => {
      if (disposed || cancelled) return
      try {
        const message = JSON.parse(event.data)
        if (message.type === 'ready') {
          ready.value = true; connecting.value = false; sessionId.value = message.sessionId; status.value = '已连接'
          if (filesOnly) return
          if (terminal.cols !== initialSize.columns || terminal.rows !== initialSize.rows) send({ type: 'resize', columns: terminal.cols, rows: terminal.rows })
          if (props.active && !searchOpen.value) terminal.focus()
        }
        else if (!filesOnly && message.type === 'output' && typeof message.data === 'string') {
          pendingOutput += message.data.length
          if (pendingOutput > 1024 * 1024) { status.value = '终端输出积压，连接已断开'; stop(); return }
          terminal.write(message.data, () => { pendingOutput -= message.data.length })
        } else if (message.type === 'closed') { status.value = `已断开（${message.reason}）`; connecting.value = false; ready.value = false }
      } catch { status.value = '终端数据错误'; stop() }
    }
    socket.onclose = () => { ready.value = false; connecting.value = false; if (status.value === '已连接' || status.value === '连接中') status.value = '连接已关闭' }
    socket.onerror = () => { if (!cancelled) status.value = '连接失败，请检查目标凭据与服务日志'; connecting.value = false; ready.value = false }
  } catch (error) { if (!cancelled) status.value = error.message || '无法建立连接'; connecting.value = false }
})
onBeforeUnmount(() => { disposed = true; clearTimeout(resizeTimer); observer?.disconnect(); stop(); terminal?.dispose() })
onDeactivated(stop)
</script>
<style scoped src="./terminalConsole.css"></style>
<style scoped>
.ssh-body { flex: 1; display: flex; min-height: 0; min-width: 0; overflow: hidden; }
.console-actions :deep([aria-pressed="true"]) { background: var(--color-fill-3); }
</style>
