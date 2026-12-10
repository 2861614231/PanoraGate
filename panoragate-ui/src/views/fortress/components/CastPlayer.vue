<template>
  <div v-loading="loading">
    <div class="player-controls"><el-button :disabled="!frames.length || busy" @click="toggle">{{ playing ? '暂停' : '播放' }}</el-button><el-button :disabled="!frames.length || busy" @click="restart">从头播放</el-button><el-select v-model="speed" style="width:100px"><el-option v-for="n in [0.5,1,2,4]" :key="n" :value="n" :label="n + ' 倍速'" /></el-select><span>{{ position.toFixed(1) }} / {{ duration.toFixed(1) }} 秒</span><el-button :disabled="!blob" @click="download">下载录像</el-button></div>
    <el-slider :model-value="position" :max="Math.max(0.1,duration)" :step="0.1" :disabled="busy || !frames.length" @change="seek" />
    <el-alert v-if="error" :title="error" type="warning" :closable="false" />
    <div ref="screen" class="record-screen" />
  </div>
</template>
<script setup>
import { Terminal } from '@xterm/xterm'
import '@xterm/xterm/css/xterm.css'
import { saveAs } from 'file-saver'
import { sshRecording } from '@/api/fortress/ssh'
const props = defineProps({ sessionId: { type: String, required: true }, startAt: { type: Number, default: 0 },
  loadRecording: { type: Function, default: sshRecording } })
const screen = ref(), loading = ref(true), error = ref(''), frames = ref([]), playing = ref(false), busy = ref(false), position = ref(0), duration = ref(0), speed = ref(1), blob = ref()
let terminal, header, index = 0, previous = performance.now(), timer, disposed = false
function apply(frame) { if (frame[1] === 'o') return frame[2]; if (frame[1] === 'r') { const [cols, rows] = frame[2].split('x').map(Number); if (cols >= 2 && cols <= 500 && rows >= 2 && rows <= 200) terminal.resize(cols, rows) } return '' }
async function renderUntil(time) {
  let output = ''
  while (index < frames.value.length && frames.value[index][0] <= time && !disposed) {
    const frame = frames.value[index++]
    if (frame[1] === 'r' || output.length > 65536) { if (output) await write(output); output = ''; }
    output += apply(frame)
  }
  if (output && !disposed) await write(output)
}
function write(data) { return new Promise(resolve => { if (disposed) resolve(); else terminal.write(data, resolve) }) }
async function seek(time) {
  if (busy.value || disposed) return
  playing.value = false; busy.value = true
  try { terminal.reset(); terminal.resize(header.width, header.height); index = 0; await renderUntil(time); position.value = time; previous = performance.now() } finally { busy.value = false }
}
async function restart() {
  if (busy.value || disposed) return
  await seek(0)
  if (!disposed) { playing.value = true; previous = performance.now() }
}
function toggle() {
  if (!playing.value && position.value >= duration.value) return restart()
  playing.value = !playing.value; previous = performance.now()
}
async function tick() {
  if (disposed) return
  const now = performance.now()
  if (playing.value && !busy.value) {
    const target = Math.min(duration.value, position.value + (now - previous) / 1000 * speed.value); busy.value = true
    try { await renderUntil(target); position.value = target; if (target >= duration.value) playing.value = false } finally { busy.value = false }
  }
  previous = performance.now(); if (!disposed) timer = setTimeout(tick, 40)
}
function download() { saveAs(blob.value, `${props.sessionId}.cast`) }
onMounted(async () => {
  terminal = new Terminal({ cols: 120, rows: 30, fontSize: 13, scrollback: 3000, disableStdin: true, theme: { background: '#101827' } }); terminal.open(screen.value)
  try {
    const data = await props.loadRecording(props.sessionId); if (disposed) return; blob.value = data
    if (data.size > 20 * 1024 * 1024) { error.value = '此录像超过网页播放器 20 MiB 限制，可下载到本地播放。'; return }
    const text = await data.text(); if (disposed) return
    const lines = text.trim().split('\n'); header = JSON.parse(lines.shift())
    if (header.version !== 2 || header.width < 2 || header.width > 500 || header.height < 2 || header.height > 200 || lines.length > 200000) throw new Error('录像格式或尺寸无效')
    let last = 0
    const parsed = lines.map(line => { const frame = JSON.parse(line); if (!Array.isArray(frame) || frame.length !== 3 || !Number.isFinite(frame[0]) || frame[0] < last || !['o','r'].includes(frame[1]) || typeof frame[2] !== 'string') throw new Error('录像帧格式无效'); last = frame[0]; return frame })
    frames.value = parsed; duration.value = last; await seek(Math.min(props.startAt, last)); timer = setTimeout(tick, 40)
  } catch (ex) { error.value = ex.message || '无法读取录像' } finally { loading.value = false }
})
onBeforeUnmount(() => { disposed = true; clearTimeout(timer); playing.value = false; terminal?.dispose(); blob.value = undefined })
</script>
<style scoped>.player-controls{display:flex;align-items:center;gap:12px;flex-wrap:wrap}.record-screen{height:480px;overflow:auto;padding:12px;background:#101827;margin-top:15px}</style>
