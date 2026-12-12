<template>
  <aside class="sftp" :class="{ standalone, dragging }" aria-label="SFTP 文件管理" @click="menu = null" @keydown.esc="menu = null"
    @dragover.prevent="dragging = can('UPLOAD')" @dragleave.self="dragging = false" @drop.prevent="drop">
    <header>
      <strong><IconFolder /> 远程文件</strong>
      <select v-if="policies.length > 1" :value="policy?.id" aria-label="文件授权" @change="selectPolicy(policies.find(p => String(p.id) === $event.target.value))">
        <option v-for="p in policies" :key="p.id" :value="p.id">{{ p.root }} · #{{ p.id }}</option>
      </select>
      <span class="spacer" />
      <button v-if="!standalone" title="收起文件管理" aria-label="收起文件管理" @click="$emit('collapse')"><IconClose /></button>
    </header>
    <template v-if="policy">
      <form class="path" @submit.prevent="load(inputPath)">
        <button type="button" aria-label="上级目录" :disabled="directory === policy.root || loading" @click="load(parent(directory))"><IconArrowUp /></button>
        <input v-model="inputPath" aria-label="远程绝对路径" spellcheck="false" @keydown.esc="inputPath = directory" />
        <button type="submit" title="打开路径" :disabled="loading">前往</button>
        <button type="button" aria-label="刷新目录" :disabled="loading" @click="load(directory)"><IconRefresh /></button>
      </form>
      <nav aria-label="远程目录">
        <button v-for="(crumb, i) in crumbs" :key="crumb.path" :title="crumb.path" @click="load(crumb.path)">{{ i ? '› ' : '' }}{{ crumb.label }}</button>
      </nav>
      <div class="tools">
        <button v-if="can('UPLOAD')" class="primary" :disabled="loading" @click="picker.click()"><IconUpload /> 上传</button>
        <input ref="picker" type="file" hidden multiple @change="pick" />
        <button v-if="can('MKDIR')" :disabled="loading" @click="change('MKDIR')">新建目录</button>
        <button v-if="can('DOWNLOAD')" :disabled="selected?.type !== 'FILE'" @click="download(selected)"><IconDownload /> 下载</button>
        <button v-if="can('RENAME')" :disabled="!editable" @click="change('RENAME')">重命名</button>
        <button v-if="can('DELETE')" class="danger" :disabled="!editable" @click="change('DELETE')">删除</button>
        <label><input type="checkbox" v-model="hidden" />隐藏文件</label>
      </div>
    </template>
    <p v-if="error" class="error" role="alert">{{ error }} <button @click="policy ? load(directory) : initialize()">重试</button></p>
    <div class="listing" @scroll="menu = null">
      <div class="line heading"><span>名称</span><span>大小</span><span>权限</span><span class="wide">用户 / 组</span><span class="wide">修改时间</span></div>
      <p v-if="loading" class="empty" role="status">正在读取…</p>
      <p v-else-if="!error && !rows.length" class="empty">此目录没有可见文件{{ can('UPLOAD') ? '，可拖入文件上传' : '' }}</p>
      <template v-else>
        <button v-for="item in rows" :key="item.name" class="line file" :class="{ chosen: selected === item }" :title="info(item)"
          @click="selected = item" @dblclick="enter(item)" @keydown.enter.prevent="enter(item)" @contextmenu.prevent="context($event, item)">
          <span dir="auto"><IconFolder v-if="item.type === 'DIRECTORY'" class="folder" /><IconFile v-else /> {{ item.name }}</span>
          <span>{{ item.type === 'FILE' ? formatBytes(item.size) : item.type === 'DIRECTORY' ? '目录' : '受限' }}</span>
          <span>{{ item.permissions }}</span><span class="wide">{{ item.owner }} / {{ item.group }}</span><span class="wide">{{ time(item) }}</span>
        </button>
      </template>
    </div>
    <footer v-if="policy">{{ rows.length }} 项 · {{ selected ? info(selected) : can('UPLOAD') ? `拖入文件上传 · 上限 ${formatBytes(maxBytes)}` : '仅显示授权范围内的文件' }}</footer>
    <section v-if="jobs.length" class="transfers">
      <div class="tools"><button @click="expanded = !expanded">{{ expanded ? '▾' : '▸' }} 传输任务 · {{ jobs.filter(active).length }} 进行中</button>
        <span class="spacer" /><button @click="clear">清除已结束</button></div>
      <div v-show="expanded" class="queue">
        <div v-for="job in jobs" :key="job.key" class="job">
          <div><span :title="join(job.dir, job.name)">{{ job.operation === 'UPLOAD' ? '↑' : '↓' }} {{ job.name }}</span>
            <button v-if="active(job)" @click="cancel(job)">取消</button></div>
          <progress :value="job.bytes" :max="job.size || 1" />
          <small :class="{ danger: job.error }">{{ job.error || job.state }} · {{ formatBytes(job.bytes) }} / {{ formatBytes(job.size) }} <template v-if="active(job)"> · {{ formatBytes(job.speed) }}/s</template></small>
        </div>
      </div>
    </section>
    <div v-if="menu" class="menu" :style="menu" @mouseleave="menu = null">
      <button v-if="selected.type === 'DIRECTORY'" @click="enter(selected)">打开目录</button>
      <button v-if="can('DOWNLOAD') && selected.type === 'FILE'" @click="download(selected)">下载文件</button>
      <button v-if="can('RENAME') && editable" @click="change('RENAME')">重命名</button>
      <button v-if="can('DELETE') && editable" class="danger" @click="change('DELETE')">删除</button>
      <button @click="copyPath">复制路径</button>
    </div>
  </aside>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { IconFolder, IconFile, IconDownload, IconUpload, IconRefresh, IconArrowUp, IconClose } from '@arco-design/web-vue/es/icon'
import * as api from '@/api/fortress/sftp'
import { formatBytes, join, parent, breadcrumbs, validName, visibleEntries } from './fileState'
import { useTransfers } from './useTransfers'
const props = defineProps({ sessionId: { type: String, required: true }, standalone: Boolean })
defineEmits(['collapse'])
const policies = ref([]), policy = ref(), maxBytes = ref(0), loading = ref(false), error = ref('')
const directory = ref(''), inputPath = ref(''), hidden = ref(false), entries = ref([]), selected = ref(), menu = ref(), picker = ref(), dragging = ref(false)
const rows = computed(() => visibleEntries(entries.value, hidden.value))
const crumbs = computed(() => breadcrumbs(directory.value, policy.value.root))
const editable = computed(() => selected.value && selected.value.type !== 'OTHER')
const can = action => !!policy.value?.actions.includes(action)
const time = item => item.modified ? new Date(item.modified).toLocaleString('zh-CN', { hour12: false }) : '—'
const info = item => `${item.name} · ${item.permissions} · ${item.owner}:${item.group} · ${time(item)}`
const message = e => e.response?.data?.msg || e.message || '文件操作失败'
const { jobs, busy, expanded, cancel, clear, enqueue, active } = useTransfers(props.sessionId, (dir, id) => {
  if (dir === directory.value && id === policy.value?.id && !loading.value) load(dir)
})
defineExpose({ busy })
watch(hidden, () => { selected.value = menu.value = null })
let revision = 0
async function initialize() {
  loading.value = true
  error.value = ''
  try {
    const { data } = await api.capabilities(props.sessionId)
    policies.value = data.policies
    maxBytes.value = data.maxBytes
    if (!data.verified) error.value = '请先在主机 SSH 设置中登记可信指纹，然后重新连接。'
    else if (!data.policies.length) error.value = '当前登录账号没有文件权限，请联系角色管理员授权。'
    else await selectPolicy(data.policies[0])
  } catch (e) { error.value = message(e) } finally { loading.value = false }
}
function selectPolicy(p) {
  policy.value = p
  entries.value = []
  directory.value = inputPath.value = p.root
  return load(p.root)
}
async function load(path) {
  const key = ++revision
  loading.value = true
  selected.value = menu.value = null
  error.value = ''
  try {
    const { data } = await api.action(props.sessionId, { grantId: policy.value.id, operation: 'LIST', path })
    if (key !== revision) return
    entries.value = data
    directory.value = inputPath.value = path
  } catch (e) {
    if (key === revision) { error.value = message(e); inputPath.value = directory.value; entries.value = [] }
  } finally { if (key === revision) loading.value = false }
}
function context(event, item) {
  selected.value = item
  menu.value = { left: `${Math.min(event.clientX, window.innerWidth - 140)}px`, top: `${Math.min(event.clientY, window.innerHeight - 190)}px` }
}
async function copyPath() {
  try { await navigator.clipboard.writeText(join(directory.value, selected.value.name)) }
  catch { error.value = '浏览器未允许访问剪贴板' }
}
function enter(item) {
  if (item.type === 'DIRECTORY') load(join(directory.value, item.name))
  else if (item.type === 'FILE' && can('DOWNLOAD')) download(item)
}
async function change(operation) {
  const item = selected.value, dir = directory.value, grantId = policy.value.id
  const data = { operation, grantId }
  if (operation === 'DELETE') {
    if (!window.confirm(`确定删除 ${join(dir, item.name)}？仅可删除文件或空目录，此操作不可撤销。`)) return
  } else {
    const name = window.prompt(operation === 'MKDIR' ? '新建目录名称' : '新名称', operation === 'RENAME' ? item.name : '')
    if (name === null || operation === 'RENAME' && name === item.name) return
    if (!validName(name)) { error.value = '名称为空或包含非法字符'; return }
    if (operation === 'MKDIR') data.path = join(dir, name)
    else data.target = join(dir, name)
  }
  data.path ??= join(dir, item.name)
  try {
    await api.action(props.sessionId, data)
    if (grantId === policy.value.id && dir === directory.value) await load(dir)
  } catch (e) { error.value = message(e) }
}
function upload(files) {
  if (!can('UPLOAD') || loading.value) return
  for (const file of files) {
    if (file.size > maxBytes.value || !validName(file.name)) { error.value = `文件名无效或超过大小限制：${file.name}`; continue }
    const existing = entries.value.find(x => x.name === file.name)
    if (existing) {
      if (existing.type !== 'FILE' || !can('OVERWRITE')) { error.value = `不能覆盖：${file.name}`; continue }
      if (!window.confirm(`覆盖 ${join(directory.value, file.name)}？`)) continue
    }
    enqueue(policy.value, directory.value, file.name, file, null, !!existing)
  }
}
function pick(e) { upload(e.target.files); e.target.value = '' }
function drop(e) { dragging.value = false; upload(e.dataTransfer.files) }
async function download(item) {
  const p = policy.value, dir = directory.value
  try {
    if (item.size > maxBytes.value) throw new Error('文件超过单次传输上限')
    const handle = window.showSaveFilePicker ? await window.showSaveFilePicker({ suggestedName: item.name }) : null
    if (!handle && item.size > 64 * 1024 * 1024) throw new Error('大文件请在支持直接保存的浏览器上通过 HTTPS 下载')
    enqueue(p, dir, item.name, null, handle)
  } catch (e) { if (e.name !== 'AbortError') error.value = message(e) }
}
onMounted(initialize)
</script>

<style scoped>
.sftp { --line:var(--color-border-2,#41516a); --accent:var(--workspace-accent,#2886ed); color:var(--color-text-1,#dce7f5); background:var(--workspace-toolbar,#182232); font-size:12px; display:flex; flex-direction:column; width:min(410px,48%); min-width:min(290px,48%); max-width:80%; min-height:0; resize:horizontal; overflow:hidden; border-right:1px solid var(--line); container-type:inline-size; }
.sftp.standalone { width:100%; max-width:100%; resize:none; }
.sftp.dragging { outline:2px dashed var(--accent); outline-offset:-4px; }
header, .tools, form, nav, .job > div, strong, button, label { display:flex; align-items:center; gap:5px; }
header, .tools, form, nav, footer { padding:6px 10px; }
header, .tools, footer { border-block:1px solid var(--line); }
header { min-height:39px; font-size:13px; }
.spacer { flex:1; }
button, input, select { font:inherit; color:inherit; border:none; background:transparent; border-radius:4px; }
button { cursor:pointer; padding:5px 7px; white-space:nowrap; }
button:hover:not(:disabled), .chosen { background:var(--color-fill-3,#30445c); }
button:disabled { opacity:.45; cursor:default; }
button.primary { background:#246bd1; color:#fff; }
button.primary:hover:not(:disabled) { background:#1655ae; }
svg { width:15px; height:15px; flex:none; vertical-align:middle; }
.folder { color:#d7a348; }
.path input, select { min-width:0; flex:1; border:1px solid var(--line); padding:5px; }
select { max-width:70%; background:var(--workspace-toolbar,#182232); }
nav { overflow:auto; padding-block:0 6px; }
nav button { max-width:100%; text-overflow:ellipsis; display:block; overflow:hidden; }
.tools { flex-wrap:wrap; gap:2px; }
.tools label { margin-left:auto; }
.listing { flex:1; overflow:auto; min-height:64px; }
.line { display:grid; width:100%; padding:7px 12px; text-align:left; grid-template-columns:minmax(0, 1fr) 79px 42px; gap:6px; border-radius:0; }
.line span, footer, .job span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.wide { display:none; }
@container (min-width:700px) { .line { grid-template-columns:minmax(0, 1fr) 105px 62px 125px 158px; padding-block:10px; } .wide { display:block; } }
.heading { position:sticky; top:0; background:var(--workspace-toolbar,#182232); border-bottom:1px solid var(--line); }
.heading, .empty, footer, small { color:var(--color-text-2,#afbed2); }
.empty, .error { padding:16px; margin:0; overflow-wrap:anywhere; }
.danger, .error { color:var(--color-danger-light-4,#f07373); }
.queue { max-height:min(185px,25vh); overflow:auto; }
.job { padding:7px 12px; border-bottom:1px solid var(--line); }
.job > div { justify-content:space-between; }
progress { width:100%; height:5px; accent-color:var(--accent); }
.menu { position:fixed; z-index:20; display:grid; padding:5px; width:130px; background:var(--workspace-toolbar,#182232); border:1px solid var(--line); box-shadow:0 4px 15px #0003; border-radius:6px; }
@media(max-width:650px) { .sftp { min-width:100%; max-width:100%; resize:none; } }
</style>
