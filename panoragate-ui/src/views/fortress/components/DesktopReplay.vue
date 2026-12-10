<template>
  <div v-loading="loading">
    <el-alert v-if="session.recordingState === 'RECOVERED'" title="此录像包含异常结束后保留的完整审计片段，未知尾部未包含在内。" type="warning" :closable="false" />
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <video v-if="url" :src="url" controls playsinline class="replay-video" />
    <template v-if="legacy"><el-button :disabled="!recording || playing" @click="play">从头播放</el-button><el-button :disabled="!playing" @click="pause">停止</el-button><span class="time">{{ elapsed }} 秒</span><canvas ref="canvas" class="replay-canvas" /></template>
  </div>
</template>
<script setup>
import { desktopRecording } from '@/api/fortress/desktop'
import { rectangle, recordingHeader } from '@/utils/desktopPackets.mjs'
const props = defineProps({ session: { type: Object, required: true } })
const legacy = ref(false)
const canvas = ref(), loading = ref(true), error = ref(''), url = ref(''), playing = ref(false), elapsed = ref(0)
let recording, disposed = false, generation = 0
function pause() { playing.value = false; generation++ }
async function play() {
  const run = ++generation; playing.value = true; elapsed.value = 0
  try {
    const header = recordingHeader(await recording.slice(0, 24).arrayBuffer()); canvas.value.width = header.width; canvas.value.height = header.height
    let offset = 24, previous = 0, keyframe = false; const start = performance.now()
    while (!disposed && run === generation && offset < recording.size) {
      if (offset + 16 > recording.size) throw new Error('录像帧头不完整')
      const frame = new DataView(await recording.slice(offset, offset + 16).arrayBuffer()), time = Number(frame.getBigUint64(0)), length = frame.getInt32(12)
      if (!Number.isSafeInteger(time) || time < previous || time > 86400000 || length < 32 || length > 8388640 || offset + 16 + length > recording.size) throw new Error('录像帧无效')
      const r = rectangle(await recording.slice(offset + 16, offset + 16 + length).arrayBuffer(), header.width, header.height)
      if (!keyframe && !r.keyframe) throw new Error('录像缺少起始关键帧'); keyframe = true
      const wait = Math.max(0, time - (performance.now() - start)); if (wait) await new Promise(resolve => setTimeout(resolve, Math.min(wait, 1000)))
      while (!disposed && run === generation && time > performance.now() - start) await new Promise(resolve => setTimeout(resolve, Math.min(100, time - (performance.now() - start))))
      if (disposed || run !== generation) return
      const bitmap = await createImageBitmap(r.image); try { if (bitmap.width !== r.width || bitmap.height !== r.height) throw new Error('录像图像尺寸错误'); if (!disposed && run === generation) canvas.value.getContext('2d').drawImage(bitmap, r.x, r.y) } finally { bitmap.close() }
      previous = time; elapsed.value = (time / 1000).toFixed(1); offset += 16 + length
    }
  } catch (ex) { if (!disposed) error.value = ex.message || '录像无法解码' } finally { if (run === generation) playing.value = false }
}
onMounted(async () => { try { const blob = await desktopRecording(props.session.id); if (disposed) return; if (!(blob instanceof Blob) || !blob.size) throw new Error('录像文件为空'); recording = blob; const prefix = new DataView(await blob.slice(0, 8).arrayBuffer()); if (prefix.byteLength === 8 && prefix.getUint32(4) === 0x66747970) url.value = URL.createObjectURL(new Blob([blob], { type: 'video/mp4' })); else { legacy.value = true; await nextTick(); const header = recordingHeader(await blob.slice(0,24).arrayBuffer()); canvas.value.width = header.width; canvas.value.height = header.height } } catch (ex) { error.value = ex.message || '无法加载录像' } finally { loading.value = false } })
onBeforeUnmount(() => { disposed = true; pause(); if (url.value) URL.revokeObjectURL(url.value); recording = undefined })
</script>
<style scoped>.replay-video,.replay-canvas{display:block;max-width:100%;max-height:70vh;margin:12px auto;background:#0f172a}.time{margin-left:12px;color:#64748b}</style>
