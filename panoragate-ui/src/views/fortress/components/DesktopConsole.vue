<template>
  <div ref="consoleRoot" class="desktop-console">
    <div class="desktop-toolbar">
      <el-tag :type="ready ? 'success' : 'info'">{{ closed ? (status === '正在断开连接' ? '断开中' : '已断开') : status }}</el-tag>
      <span v-if="accountName" class="desktop-account" :title="accountName">{{ manualLogin ? '手动账号' : '授权账号' }}：{{ accountName }}</span>
      <span v-else-if="manualLogin" class="desktop-account">手动认证</span>
      <span class="session-id" :title="sessionId">{{ sessionId }}</span>
      <el-button v-if="ready && (cap.clipboardUploadEnabled || cap.clipboardDownloadEnabled)" size="small" :type="panel === 'clipboard' ? 'primary' : 'default'" @click="togglePanel('clipboard')">
        剪贴板{{ unread ? ' · 新内容' : '' }}
      </el-button>
      <el-button v-if="ready" size="small" :type="panel === 'files' ? 'primary' : 'default'" @click="openFiles">文件传输</el-button>
      <el-button v-if="fullscreenAvailable" size="small" :disabled="(!ready && !fullscreen) || fullscreenPending" @click="toggleFullscreen">
        {{ fullscreen ? '退出全屏' : '全屏' }}
      </el-button>
      <el-button size="small" :disabled="!ready" @click="secureAttention">Ctrl+Alt+Delete</el-button>
      <el-button size="small" :disabled="closed" @click="disconnect">断开连接</el-button>
    </div>
    <p v-if="fullscreenError && !closed" class="desktop-notice" role="status">{{ fullscreenError }}</p>
    <div v-if="!closed" class="desktop-body">
      <aside v-show="panel" class="exchange-panel" aria-label="桌面交换面板">
        <div class="exchange-title"><b>{{ panel === 'clipboard' ? '文本剪贴板' : cap.fileTransferEnabled ? 'RDP 文件传输' : 'SFTP 文件传输' }}</b>
          <el-button v-if="panel === 'files' && files" link @click="closeFiles">断开文件会话</el-button>
          <el-button link aria-label="收起交换面板" @click="togglePanel(panel)">收起</el-button>
        </div>
        <div v-show="panel === 'clipboard'" class="clipboard-panel">
          <template v-if="cap.clipboardUploadEnabled">
            <label>本机 → 远程桌面</label>
            <textarea v-model="localText" aria-label="本机文本" :maxlength="cap.clipboardMaxChars" placeholder="在此粘贴本机文本" spellcheck="false" />
            <div><el-button size="small" :disabled="!localText" @click="sendClipboard(localText, false)">发送到剪贴板</el-button>
              <el-button type="primary" size="small" :disabled="!localText" @click="sendClipboard(localText, true)">粘贴到远程</el-button></div>
          </template>
          <template v-if="cap.clipboardDownloadEnabled">
            <label>远程桌面 → 本机</label>
            <textarea readonly :value="remoteText" aria-label="远程文本" placeholder="在远程桌面复制文本后显示在这里" spellcheck="false" @focus="$event.target.select()" />
            <div><el-button type="primary" size="small" :disabled="!remoteText" @click="copyLocal()">复制到本机</el-button>
              <el-button size="small" @click="clearClipboard">清空面板</el-button></div>
          </template>
          <p role="status">{{ clipboardStatus || `仅支持文本，最多 ${cap.clipboardMaxChars} 个字符。聚焦桌面时可使用 Ctrl+C / Ctrl+V。` }}</p>
        </div>
        <RdpDrive v-if="driveMounted && ready" v-show="panel === 'files'" ref="drivePanel" :cap="cap" :session-id="sessionId" />
        <slot v-if="files && ready" name="files" :visible="panel === 'files'" :register="registerFiles" />
      </aside>
      <div class="desktop-viewport">
      <div ref="surface" class="desktop-surface" :style="surfaceStyle" tabindex="0" @contextmenu.prevent @mousedown.prevent="pointer($event, 'down')" @mouseup="pointer($event, 'up')" @mousemove="move" @pointercancel="releaseInput" @wheel.prevent="wheel" @keydown="keydown" @paste.prevent="pasteLocal" @keyup.prevent="key($event, 'up')" @blur="releaseInput">
        <canvas :key="canvasGeneration" ref="canvas" class="desktop-frame" width="1280" height="720" />
        <canvas ref="cursorCanvas" class="desktop-cursor" aria-hidden="true" hidden />
        <div class="watermark">PanoraGate · 全景御维<br />{{ sessionId }}</div>
      </div>
    </div>
    </div>
    <div v-else class="desktop-ended">
      <strong role="status">{{ status }}</strong>
      <span v-if="sessionId">会话编号：{{ sessionId }}</span>
      <span>如需继续，请从资产列表重新发起连接。</span>
    </div>
  </div>
</template>
<script setup>
import RdpDrive from './RdpDrive.vue'
import { desktopTicket } from '@/api/fortress/desktop'
const props = defineProps({ connection: { type: Object, required: true }, active: { type: Boolean, default: true }, files: Object })
const emit = defineEmits(['credentials-sent', 'open-files', 'close-files'])
const isRdp = props.connection.protocol === 'rdp'
const canvasGeneration = ref(0), cursorCanvas = ref(), size = shallowRef({ width: 1280, height: 720 })
const surfaceStyle = computed(() => {
  const { width, height } = size.value
  const ratio = width / height
  return { '--frame-width': `${width}px`, '--height-fit-width': `${100 * ratio}cqh`, '--legacy-fit-width': `${68 * ratio}vh`,
    aspectRatio: `${width} / ${height}`, cursor: remoteCursor.value ? 'none' : 'default' }
})
let rendererTimer, canvasTransferred = false, cursorShape = null, remoteReady = false
const surface = ref(), canvas = ref(), ready = ref(false), remoteCursor = ref(false), status = ref('正在连接'), sessionId = ref('')
const accountName = ref(''), manualLogin = ref(false)
const closed = ref(false)
const consoleRoot = ref(), fullscreenAvailable = ref(false), fullscreen = ref(false), fullscreenPending = ref(false), fullscreenError = ref('')
let socket, decoder, disposed = false, heartbeat, disconnectRequested = false, width = 1280, height = 720, lastMove = 0, pressedButtons = 0
let lastPoint = { x: 0, y: 0 }
const cap = shallowRef({}), panel = ref(''), fileConsole = ref(), drivePanel = ref(), driveMounted = ref(false)
const remoteText = ref(''), localText = ref(''), clipboardStatus = ref(''), unread = ref(false)
let copyUntil = 0
function togglePanel(name) {
  panel.value = panel.value === name ? '' : name
  if (panel.value === 'clipboard') unread.value = false
  if (!panel.value) surface.value?.focus()
}
function openFiles() {
  if (cap.value.fileTransferEnabled) driveMounted.value = true
  else if (!props.files) { leaveFullscreen(); emit('open-files'); return }
  togglePanel('files')
}
watch(() => props.files, files => { if (files) panel.value = 'files' })
function registerFiles(value) { fileConsole.value = value }
function closeFiles() {
  if (fileConsole.value?.confirmClose?.() === false) return
  emit('close-files'); panel.value = ''
}
function confirmClose() {
  if (drivePanel.value?.busy && !window.confirm('文件仍在传输，断开将取消任务并清空交换盘。确定断开吗？')) return false
  return fileConsole.value?.confirmClose?.() !== false
}
function disconnect() { if (confirmClose()) stop() }
defineExpose({ confirmClose })
function clearClipboard() {
  remoteText.value = localText.value = clipboardStatus.value = ''
  unread.value = false; copyUntil = 0
}
function sendClipboard(text, paste) {
  if (!props.active || !ready.value || !cap.value.clipboardUploadEnabled || !text) return
  if (text.length > cap.value.clipboardMaxChars || text.includes('\0')) {
    clipboardStatus.value = `无法发送：文本含空字符或超过 ${cap.value.clipboardMaxChars} 个字符。`
    panel.value = 'clipboard'; return
  }
  releaseInput()
  send({ type: 'clipboard', text, paste })
  localText.value = ''; clipboardStatus.value = '已发送到远程会话。'
  if (paste) surface.value?.focus({ preventScroll: true })
}
function pasteLocal(event) {
  if (cap.value.clipboardUploadEnabled) sendClipboard(event.clipboardData?.getData('text/plain'), true)
}
async function copyLocal() {
  if (!props.active || !ready.value || !remoteText.value || !cap.value.clipboardDownloadEnabled) return
  try {
    await navigator.clipboard.writeText(remoteText.value)
    unread.value = false; clipboardStatus.value = '已复制到本机。'
  } catch {
    clipboardStatus.value = '浏览器未允许写入剪贴板，请选中远程文本后手动复制。'
    panel.value = 'clipboard'
  }
}
function remoteClipboard(text) {
  if (!cap.value.clipboardDownloadEnabled || typeof text !== 'string' || text.length > cap.value.clipboardMaxChars) return
  remoteText.value = text; unread.value = panel.value !== 'clipboard' && !!text
  clipboardStatus.value = '已收到远程文本。'
  // Only write the OS clipboard in response to a recent copy gesture on the focused, visible desktop.
  if (performance.now() < copyUntil && document.hasFocus() && document.activeElement === surface.value && !document.hidden) copyLocal()
  copyUntil = 0
}
function keydown(event) {
  const shortcut = (event.ctrlKey || event.metaKey) && !event.altKey && !event.shiftKey
  if (shortcut && event.code === 'KeyV' && cap.value.clipboardUploadEnabled) return // allow the trusted browser paste event
  event.preventDefault()
  if (shortcut && event.code === 'KeyC' && cap.value.clipboardDownloadEnabled) copyUntil = performance.now() + 1800
  key(event, 'down')
}
const keys = new Map()
const mask = button => [1, 4, 2][button] || 0
function send(value) {
  if (socket?.readyState !== WebSocket.OPEN) return
  if (socket.bufferedAmount > 1048576) { if (!closed.value) stop('网络拥塞'); return }
  try { socket.send(JSON.stringify(value)) }
  catch { if (!closed.value) stop('桌面连接已中断') }
}
function point(event) {
  const r = canvas.value.getBoundingClientRect()
  if (!r.width || !r.height) return lastPoint
  return { x: Math.max(0, Math.min(width - 1, Math.floor((event.clientX - r.left) * width / r.width))), y: Math.max(0, Math.min(height - 1, Math.floor((event.clientY - r.top) * height / r.height))) }
}
function releaseMissing(buttons, position = lastPoint) {
  for (const button of [0, 1, 2]) {
    const bit = mask(button)
    if (!(pressedButtons & bit) || (buttons & bit)) continue
    pressedButtons &= ~bit
    send({ type: 'mouse', action: 'up', button, buttons: pressedButtons, ...position })
  }
}
function pointer(event, action) {
  if (!ready.value || event.button < 0 || event.button > 2) return
  const position = point(event); lastPoint = position
  if (action === 'down') {
    surface.value.focus(); releaseMissing(event.buttons, position)
    pressedButtons |= mask(event.button)
  } else {
    if (!(pressedButtons & mask(event.button))) return
    pressedButtons &= ~mask(event.button)
  }
  send({ type: 'mouse', action, button: event.button, buttons: pressedButtons, ...position })
}
function move(event) {
  if (!ready.value) return
  const position = point(event); lastPoint = position
  releaseMissing(event.buttons, position)
  const now = performance.now(); if (now - lastMove < 16) return
  lastMove = now; send({ type: 'mouse', action: 'move', button: 0, buttons: pressedButtons, ...position })
}
function windowRelease(event) {
  if (event.button < 0 || event.button > 2) return
  releaseMissing(pressedButtons & ~mask(event.button))
}
function wheel(event) {
  if (!ready.value) return
  lastPoint = point(event)
  send({ type: 'wheel', ...lastPoint, deltaX: Math.max(-1000, Math.min(1000, event.deltaX)), deltaY: Math.max(-1000, Math.min(1000, event.deltaY)) })
}
function key(event, action) {
  if (!ready.value || !/^[A-Za-z][A-Za-z0-9]{0,31}$/.test(event.code)) return
  // Escape exits the local fullscreen view; it is not an input for the remote desktop in this mode.
  if (event.code === 'Escape' && fullscreen.value) {
    if (action === 'down') leaveFullscreen()
    return
  }
  if (action === 'down') keys.set(event.code, event.key)
  else if (!keys.delete(event.code)) return
  send({ type: 'key', action, code: event.code, key: event.key, repeat: event.repeat })
}
function releaseInput() {
  for (const [code, value] of keys) send({ type: 'key', action: 'up', code, key: value, repeat: false })
  keys.clear(); releaseMissing(0)
}
watch(() => props.active, active => {
  if (!active) { copyUntil = 0; releaseInput(); surface.value?.blur(); leaveFullscreen() }
})
function visibility() { if (document.visibilityState !== 'visible') releaseInput() }
function fullscreenChanged() {
  const active = Boolean(consoleRoot.value && document.fullscreenElement === consoleRoot.value)
  if (fullscreen.value === active) return
  fullscreen.value = active
  fullscreenError.value = ''
  releaseInput()
  if (props.active && ready.value) surface.value?.focus({ preventScroll: true })
}
function leaveFullscreen(element = consoleRoot.value) {
  if (element && document.fullscreenElement === element) document.exitFullscreen().catch(() => {})
}
async function toggleFullscreen() {
  const element = consoleRoot.value
  if (!element || !fullscreenAvailable.value || fullscreenPending.value) return
  fullscreenError.value = ''
  fullscreenPending.value = true
  try {
    if (document.fullscreenElement === element) await document.exitFullscreen()
    else if (!closed.value && props.active && ready.value) {
      await element.requestFullscreen({ navigationUI: 'hide' })
      if (closed.value || disposed || !props.active) leaveFullscreen(element)
    }
  } catch { fullscreenError.value = '浏览器未能切换全屏。' }
  finally { fullscreenPending.value = false }
}
function secureAttention() {
  if (!ready.value) return
  const sequence = [['ControlLeft', 'Control'], ['AltLeft', 'Alt'], ['Delete', 'Delete']]
  for (const [code, value] of sequence) send({ type: 'key', action: 'down', code, key: value, repeat: false })
  for (const [code, value] of [...sequence].reverse()) send({ type: 'key', action: 'up', code, key: value, repeat: false })
}
function stop(reason) {
  if (closed.value) return
  clearClipboard(); panel.value = ''; if (props.files) emit('close-files')
  closed.value = true; ready.value = false; releaseInput(); clearInterval(heartbeat); clearTimeout(rendererTimer)
  leaveFullscreen()
  decoder?.terminate(); decoder = undefined
  if (typeof reason === 'string') status.value = reason
  if (!socket || socket.readyState === WebSocket.CLOSED) {
    socket = undefined
    if (typeof reason !== 'string') status.value = '连接已取消'
    return
  }
  // Keep the close handler alive until the peer responds. The old framebuffer is already hidden.
  if (typeof reason !== 'string') { disconnectRequested = true; status.value = '正在断开连接' }
  send({ type: 'close' })
  socket.close()
}
function completeDisconnect(event) {
  socket = undefined
  const normal = event.wasClean && event.code === 1000
  if (disconnectRequested) status.value = normal ? '连接已关闭' : '本地已断开，未收到正常关闭确认'
  else if (!closed.value) stop(normal ? '连接已关闭' : '桌面连接已中断')
}
async function configureBitmapRenderer(worker) {
  if (canvasTransferred) {
    canvasGeneration.value++
    await nextTick()
    canvasTransferred = false
  }
  if (!closed.value && worker === decoder) worker.postMessage({ type: 'renderer-init' })
}
function configureRenderer(worker, supported) {
  if (supported && typeof canvas.value?.transferControlToOffscreen === 'function') {
    try {
      const target = canvas.value.transferControlToOffscreen()
      canvasTransferred = true
      worker.postMessage({ type: 'renderer-init', canvas: target }, [target])
      return
    } catch { /* A transferred canvas cannot be reused by the bitmap fallback. */ }
  }
  configureBitmapRenderer(worker).catch(failRender)
}
function drawCursor(update) {
  const layer = cursorCanvas.value
  if (!layer || !update) return
  if ('shape' in update) {
    cursorShape = update.shape
    if (cursorShape) {
      layer.width = cursorShape.width; layer.height = cursorShape.height
      layer.getContext('2d').putImageData(new ImageData(cursorShape.pixels, cursorShape.width, cursorShape.height), 0, 0)
    }
  }
  layer.hidden = !update.visible || !cursorShape
  if (layer.hidden) return
  const { hotX, hotY } = cursorShape
  layer.style.left = ((update.x - hotX) / width * 100) + '%'
  layer.style.top = ((update.y - hotY) / height * 100) + '%'
  layer.style.width = (cursorShape.width / width * 100) + '%'
  layer.style.height = (cursorShape.height / height * 100) + '%'
}
function failRender(error) { stop(error?.message || '画面解码失败，已断开') }
function showReady() {
  if (!ready.value) { ready.value = true; status.value = '已连接'; if (props.active) surface.value.focus() }
}
function startDecoder() {
  decoder = props.connection.protocol === 'rdp'
    ? new Worker(new URL('../../../utils/rdpFrameWorker.js', import.meta.url), { type: 'module' })
    : new Worker(new URL('../../../utils/vncFrameWorker.js', import.meta.url), { type: 'module' })
  const worker = decoder
  decoder.onerror = () => failRender()
  decoder.onmessage = ({ data }) => {
    if (closed.value || worker !== decoder) { data.bitmap?.close(); return }
    if (data.type === 'renderer-capabilities') { configureRenderer(worker, data.offscreen2d); return }
    if (data.type === 'renderer-fallback') { configureBitmapRenderer(worker).catch(failRender); return }
    if (data.type === 'renderer-ready') { clearTimeout(rendererTimer); return }
    if (data.type === 'error') { stop(data.message || '桌面画面错误'); return }
    if (data.type !== 'frame') return
    try {
      if (disposed || closed.value) return
      if (!Number.isInteger(data.width) || !Number.isInteger(data.height) || data.width < 1 || data.width > 7680 || data.height < 1 || data.height > 4320) throw new Error('桌面尺寸无效')
      if (width !== data.width || height !== data.height) {
        width = data.width; height = data.height; size.value = { width, height }
      }
      if (!data.rendered && (canvas.value.width !== width || canvas.value.height !== height)) {
        canvas.value.width = width; canvas.value.height = height
      }
      if (data.bitmap) canvas.value.getContext('2d', { alpha: false }).drawImage(data.bitmap, data.x || 0, data.y || 0)
      remoteCursor.value = data.cursor
      drawCursor(data.cursorState)
      if (data.ack && remoteReady) showReady()
      if (data.ack) send(isRdp
        ? { type: 'frame-ack', frameId: data.ack.frameId, totalFramesDecoded: data.ack.totalFramesDecoded }
        : { type: 'vnc-ack', sequence: data.ack })
    } catch (error) { stop(error.message || '桌面画面错误') }
    finally { data.bitmap?.close() }
  }
  rendererTimer = setTimeout(() => failRender(new Error('桌面图形渲染初始化超时')), 10000)
  worker.postMessage({ type: 'renderer-probe' })
}
onMounted(async () => {
  window.addEventListener('mouseup', windowRelease); window.addEventListener('pointerup', windowRelease)
  window.addEventListener('blur', releaseInput); document.addEventListener('visibilitychange', visibility)
  fullscreenAvailable.value = document.fullscreenEnabled && typeof consoleRoot.value?.requestFullscreen === 'function'
  document.addEventListener('fullscreenchange', fullscreenChanged)
  try {
    if (!['rdp', 'vnc'].includes(props.connection.protocol)) throw new Error('不支持的桌面协议')
    const request = desktopTicket({ ...props.connection, width, height })
    emit('credentials-sent')
    const { data } = await request
    if (disposed || closed.value) return
    startDecoder()
    const url = new URL(`${import.meta.env.VITE_APP_BASE_API.replace(/\/$/, '')}/fortress/desktop/ws`, location.origin); url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
    socket = new WebSocket(url, ['panoragate', `ticket.${data.ticket}`]); socket.binaryType = 'arraybuffer'
    socket.onopen = () => { if (!closed.value) heartbeat = setInterval(() => send({ type: 'ping' }), 20000) }
    socket.onmessage = event => {
      if (disposed || closed.value) return
      try {
        if (event.data instanceof ArrayBuffer) { decoder.postMessage(event.data, [event.data]); return }
        const message = JSON.parse(event.data)
        if (message.type === 'session') {
          sessionId.value = message.sessionId
          accountName.value = typeof message.accountName === 'string' ? message.accountName : ''
          manualLogin.value = message.manualLogin === true
        }
        else if (message.type === 'ready') {
          if (message.transport !== (props.connection.protocol === 'rdp' ? 'gfx' : 'rfb')) throw new Error('桌面服务与浏览器协议版本不一致')
          cap.value = message
          if (message.sessionId) sessionId.value = message.sessionId
          remoteReady = true
        } else if (message.type === 'clipboard') remoteClipboard(message.text)
        else if (message.type === 'clipboard-status') { clipboardStatus.value = message.message; panel.value = 'clipboard' }
        else if (message.type === 'error') { stop(message.message || '桌面连接失败') }
        else if (message.type === 'status') status.value = message.message
      } catch (error) { stop(error.message || '桌面协议错误') }
    }
    socket.onclose = completeDisconnect
    socket.onerror = () => stop('桌面连接失败')
  } catch (error) { stop(error.message || '无法连接桌面') }
})
onBeforeUnmount(() => {
  disposed = true; stop(); window.removeEventListener('mouseup', windowRelease); window.removeEventListener('pointerup', windowRelease)
  window.removeEventListener('blur', releaseInput); document.removeEventListener('visibilitychange', visibility)
  document.removeEventListener('fullscreenchange', fullscreenChanged)
})
onDeactivated(stop)
</script>
<style scoped>
.desktop-console { height: var(--desktop-console-height, 100dvh); min-width: 0; display: flex; flex-direction: column; }
.desktop-console:fullscreen { height: 100%; padding: 10px 12px; box-sizing: border-box; background: var(--pg-surface, #fff); --fullscreen-frame-width: 100%; }
.desktop-console:fullscreen .desktop-viewport { background: #0f172a; }
.desktop-toolbar { display: flex; align-items: center; flex-wrap: wrap; flex: none; gap: 10px; margin-bottom: 12px; }
.desktop-notice { margin: 0 0 8px; color: var(--pg-muted, #64748b); font-size: 12px; }
.desktop-toolbar :deep(.el-button + .el-button) { margin-left: 0; }
.desktop-account, .session-id { font-size: 12px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.desktop-account { max-width: min(40%, 20em); color: var(--pg-text, #334155); }
.session-id { flex: 1; min-width: 0; color: var(--pg-muted, #64748b); }
.desktop-body { display:flex; position:relative; flex:1; min-height:0; min-width:0; gap:10px; }
.exchange-panel { width:min(400px, 43%); display:flex; flex-direction:column; min-height:0; border:1px solid var(--pg-border,#ccd4df); border-radius:6px; background:var(--pg-surface,#fff); color:var(--pg-text,#334155); overflow:hidden; }
.exchange-title { display:flex; align-items:center; gap:8px; padding:10px 12px; font-size:13px; border-bottom:1px solid var(--pg-border,#ccd4df); }
.exchange-title b { margin-right:auto; }
.clipboard-panel { display:flex; flex-direction:column; padding:14px; gap:10px; overflow:auto; font-size:13px; }
.clipboard-panel textarea { background:var(--pg-surface,#fff); color:inherit; font:inherit; border:1px solid var(--pg-border,#ccd4df); border-radius:4px; padding:8px; min-height:90px; height:16vh; resize:vertical; }
.clipboard-panel p { line-height:1.6; color:var(--pg-muted,#64748b); }
@media (max-width:760px) { .exchange-panel { position:absolute; inset:0 auto 0 0; width:min(95%,400px); z-index:2; } }
.desktop-viewport { display: grid; place-items: center; flex: 1; min-width: 0; min-height: 0; padding: 2px; container-type: size; }
.desktop-ended { display: flex; flex: 1; flex-direction: column; align-items: center; justify-content: center; gap: 8px; color: var(--pg-muted, #64748b); }
.desktop-ended strong { color: var(--pg-text, #334155); }
/* One box for the framebuffer, pointer coordinates, cursor and watermark. */
.desktop-surface {
  position: relative; width: min(100%, var(--fullscreen-frame-width, var(--frame-width)), var(--legacy-fit-width));
  outline: 2px solid #334155; background: #0f172a; touch-action: none; overflow: hidden;
}
@supports (width: 1cqh) {
  .desktop-surface { width: min(100%, var(--fullscreen-frame-width, var(--frame-width)), var(--height-fit-width)); }
}
.desktop-surface:focus { outline-color: #409eff; }
.desktop-frame { display: block; position: absolute; inset: 0; width: 100%; height: 100%; }
.desktop-cursor { position: absolute; pointer-events: none; }
.desktop-cursor[hidden] { display: none; }
.watermark { position: absolute; right: 20px; bottom: 20px; pointer-events: none; color: #fff9; text-shadow: 0 1px 2px #000; font-size: 13px; text-align: right; }
</style>
