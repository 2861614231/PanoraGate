<template>
  <section class="drive" aria-label="RDP 文件交换盘" @dragover.prevent @drop.prevent="upload($event.dataTransfer.files)">
    <header><strong>文件交换盘</strong><span class="spacer" />
      <el-button v-if="cap.fileTransferDownloadEnabled" size="small" :disabled="busy" :loading="loading" @click="refresh">刷新</el-button>
      <el-button v-if="cap.fileTransferUploadEnabled" type="primary" size="small" :disabled="busy" @click="picker.click()">上传文件</el-button>
      <input ref="picker" hidden type="file" multiple @change="pick" />
    </header>
    <p>远程桌面中打开「此电脑」下的 <b>{{ cap.fileTransferDriveName }}</b>，或在资源管理器中输入：</p>
    <code>{{ drivePath }}</code>
    <p>仅支持根目录文件。将需要下载的文件复制到此盘后刷新。断开连接时交换盘会清空。</p>
    <div v-if="busy" class="progress"><span>{{ current }} · {{ formatBytes(bytes) }} / {{ formatBytes(size) }}</span>
      <el-button size="small" @click="controller?.abort()">取消</el-button><progress :value="bytes" :max="size || 1" /></div>
    <p v-if="notice" role="status">{{ notice }}</p>
    <div v-if="cap.fileTransferDownloadEnabled" class="files">
      <div v-for="item in entries" :key="item.name" class="entry">
        <span :title="item.name">{{ item.name }}<small>{{ formatBytes(item.size) }} · {{ new Date(item.modified).toLocaleString() }}</small></span>
        <el-button link type="primary" :disabled="busy" @click="download(item)">下载</el-button>
      </div>
      <p v-if="!loading && !entries.length">交换盘暂无可下载文件</p>
    </div>
  </section>
</template>
<script setup>
import { driveList, driveUpload, driveDownload } from '@/api/fortress/desktop'
import { formatBytes } from './sftp/fileState'
const props = defineProps({ sessionId: String, cap: Object })
const drivePath = computed(() => `\\\\tsclient\\${props.cap.fileTransferDriveName}`)
const picker = ref(), entries = ref([]), busy = ref(false), loading = ref(false), notice = ref('')
const current = ref(''), bytes = ref(0), size = ref(0)
let controller, disposed = false
const errorText = error => error.response?.data?.msg || error.message || '文件传输失败'
function progress(n) { bytes.value = n }
async function refresh() {
  if (disposed || !props.cap.fileTransferDownloadEnabled) return
  loading.value = true
  try { entries.value = (await driveList(props.sessionId)).data }
  catch (error) { notice.value = errorText(error) } finally { loading.value = false }
}
function pick(event) { upload(Array.from(event.target.files)); event.target.value = '' }
async function upload(files) {
  if (!props.cap.fileTransferUploadEnabled || busy.value || !files.length) return
  const batch = Array.from(files)
  busy.value = true; notice.value = ''; controller = new AbortController()
  try {
    for (const file of batch) {
      if (disposed || controller.signal.aborted) return
      current.value = file.name; bytes.value = 0; size.value = file.size
      if (file.size > props.cap.fileTransferMaxFileBytes) throw new Error(`文件超过 ${formatBytes(props.cap.fileTransferMaxFileBytes)} 限制`)
      await driveUpload(props.sessionId, file, controller.signal, progress)
    }
    notice.value = `已上传 ${batch.length} 个文件，请在远程交换盘中取用。`
  } catch (error) { notice.value = controller.signal.aborted ? '已取消' : errorText(error) }
  finally { busy.value = false; refresh() }
}
async function download(item) {
  if (busy.value) return
  busy.value = true; notice.value = ''; controller = new AbortController()
  current.value = item.name; bytes.value = 0; size.value = item.size
  try {
    const handle = window.showSaveFilePicker ? await window.showSaveFilePicker({ suggestedName: item.name }) : null
    if (disposed || controller.signal.aborted) return
    if (!handle && item.size > 64 * 1024 * 1024) throw new Error('大文件请使用支持直接保存的 HTTPS 浏览器')
    await driveDownload(props.sessionId, item, handle, controller.signal, progress)
    notice.value = '下载完成'
  } catch (error) { notice.value = controller.signal.aborted || error.name === 'AbortError' ? '已取消' : errorText(error) }
  finally { busy.value = false }
}
function beforeUnload(e) { if (busy.value) { e.preventDefault(); e.returnValue = '' } }
onMounted(() => { refresh(); window.addEventListener('beforeunload', beforeUnload) })
onBeforeUnmount(() => { disposed = true; controller?.abort(); window.removeEventListener('beforeunload', beforeUnload) })
defineExpose({ busy })
</script>
<style scoped>
.drive { padding:12px; overflow:auto; font-size:13px; }
header,.entry,.progress { display:flex; gap:6px; align-items:center; justify-content:space-between; }
.spacer { flex:1; }
p,small { color:var(--pg-muted,#64748b); line-height:1.6; }
code { padding:5px; background:var(--pg-subtle,#eee); user-select:all; }
.entry { padding:10px 0; border-top:1px solid var(--pg-border,#ccc); }
.entry span,.progress span { min-width:0; overflow-wrap:anywhere; }
small { display:block; }
.progress { flex-wrap:wrap; }
progress { width:100%; }
</style>
