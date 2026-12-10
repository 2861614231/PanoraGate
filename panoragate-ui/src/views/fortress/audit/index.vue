<template>
  <div class="app-container pg-page">
    <div class="pg-page-body">
      <div class="pg-list-toolbar">
        <div class="pg-list-filters">
          <ProtocolFilter v-model="query.protocol" />
          <el-select v-model="query.status" aria-label="会话状态" placeholder="全部状态" style="width: 150px"><el-option label="全部状态" value="" /><el-option v-for="(label, value) in states" :key="value" :label="label" :value="value" /></el-select>
          <el-input v-model="query.keyword" prefix-icon="Search" clearable placeholder="搜索资产、IP、账号或用户名" maxlength="100" @keyup.enter="reset" />
          <el-button icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        </div>
        <el-button v-if="canViewStorage" icon="FolderOpened" @click="showStorage">录像存储</el-button>
      </div>
      <ListTable :data="rows" v-loading="loading" :row-key="row => row.source + ':' + row.id">
        <el-table-column prop="id" label="会话编号" min-width="275" show-overflow-tooltip />
        <el-table-column prop="assetName" label="资产" min-width="160" show-overflow-tooltip />
        <el-table-column prop="hostAddress" label="IP" min-width="150" />
        <el-table-column label="协议" width="145"><template #default="{ row }"><ProtocolBadge :protocol="row.protocol" /></template></el-table-column>
        <el-table-column prop="accountName" label="账号" min-width="115" />
        <el-table-column prop="userName" label="用户名" min-width="110" show-overflow-tooltip><template #default="{ row }">{{ row.userName || '—' }}</template></el-table-column>
        <el-table-column label="入口" width="105"><template #default="{ row }">{{ row.entryType === 'NATIVE' ? '原生 SSH' : '网页' }}</template></el-table-column>
        <el-table-column label="状态" width="105"><template #default="{ row }"><el-tag :type="row.state === 'ACTIVE' ? 'success' : row.state === 'FAILED' ? 'danger' : 'info'">{{ states[row.state] || row.state }}</el-tag></template></el-table-column>
        <el-table-column prop="startedAt" label="开始时间（北京时间）" min-width="175" :formatter="formatTime" />
        <el-table-column prop="endedAt" label="结束时间（北京时间）" min-width="175" :formatter="formatTime" />
        <el-table-column label="操作" width="240" fixed="right"><template #default="{ row }">
          <el-button link type="primary" @click="showEvents(row)">{{ row.source === 'desktop' ? '会话事件' : '命令审计' }}</el-button>
          <el-button v-if="canReplay(row)" link type="primary" @click="play(row)">录像回放</el-button>
          <el-button v-if="canClose(row)" link type="danger" @click="close(row)">关闭</el-button>
        </template></el-table-column>
      </ListTable>
      <ListPagination v-model:page="page" v-model:page-size="pageSize" :total="total" />
    </div>
    <el-drawer v-model="drawer" :title="selected?.source === 'desktop' ? '会话事件' : '命令审计'" size="min(1100px, 95vw)">
      <template v-if="selected">
        <p>会话编号：{{ selected.id }}</p>
        <p>{{ selected.assetName }} · {{ selected.hostAddress }} · {{ selected.accountName }}<span v-if="selected.closeReason"> · {{ selected.closeReason }}</span></p>
        <el-button :loading="eventsLoading" @click="reloadEvents">刷新记录</el-button>
        <el-switch v-if="selected.source !== 'desktop'" v-model="showRawEvents" active-text="原始事件" @change="reloadEvents" />
        <el-table :data="events" v-loading="eventsLoading" row-key="id">
          <el-table-column prop="id" :label="groupCommands ? '命令编号' : '事件 ID'" width="100" />
          <el-table-column prop="phase" label="阶段" width="110"><template #default="{ row }">{{ selectDictLabel(fortress_audit_phase, row.phase) || '—' }}</template></el-table-column>
          <el-table-column :label="selected.source === 'desktop' ? '事件' : '命令'" min-width="200"><template #default="{ row }"><pre class="audit-text">{{ row.commandText }}</pre></template></el-table-column>
          <el-table-column label="输出 / 原因" min-width="240"><template #default="{ row }"><pre class="audit-text" :class="{ 'audit-terminal-output': groupedSsh }">{{ formatOutput(row) }}</pre><el-tag v-if="row.contentTruncated" type="warning">已截断</el-tag></template></el-table-column>
          <el-table-column prop="outcome" label="结果" width="110"><template #default="{ row }">{{ selectDictLabel(fortress_audit_outcome, row.outcome) || '—' }}</template></el-table-column>
          <el-table-column v-if="selected.source === 'ssh'" label="录像位置" width="110"><template #default="{ row }"><el-button link :disabled="!canReplay(selected)" @click="play(selected, row.timeOffset / 1000)">{{ (row.timeOffset / 1000).toFixed(1) }} 秒</el-button></template></el-table-column>
        </el-table>
        <el-button v-if="hasMore" :loading="eventsLoading" @click="moreEvents">加载更多记录</el-button>
      </template>
    </el-drawer>
    <el-dialog v-model="player" title="录像回放" width="95vw" destroy-on-close>
      <p v-if="player && playing?.source === 'database'" class="audit-replay-note">由已保存的命令审计重建，不包含逐键输入和光标操作。</p>
      <CastPlayer v-if="player && (playing?.source === 'ssh' || playing?.source === 'database')"
        :key="`${playing.source}:${playing.id}:${startAt}`" :session-id="playing.id" :start-at="startAt"
        :load-recording="playing.source === 'database' ? loadDatabaseRecording : ssh.sshRecording" />
      <DesktopReplay v-else-if="player && playing?.source === 'desktop'" :session="playing" />
    </el-dialog>
    <el-dialog v-model="storageDialog" title="录像存储" width="min(680px, 95vw)">
      <div v-loading="storageLoading">
        <el-alert v-if="storageError" title="存储状态读取失败，请重试。" type="error" :closable="false" />
        <el-descriptions v-if="storage" :column="2" border>
          <el-descriptions-item label="状态">{{ storageStates[storage.storage.status] || storage.storage.status }}</el-descriptions-item>
          <el-descriptions-item label="录像占用">{{ bytes(storage.storage.usedBytes) }}</el-descriptions-item>
          <el-descriptions-item label="容量限制">{{ storage.storage.totalLimitBytes ? bytes(storage.storage.totalLimitBytes) : '未设置' }}</el-descriptions-item>
          <el-descriptions-item label="磁盘可用">{{ bytes(storage.storage.usableBytes) }}</el-descriptions-item>
          <el-descriptions-item label="保留空闲">{{ bytes(storage.storage.minimumFreeBytes) }}</el-descriptions-item>
          <el-descriptions-item label="文件数量">{{ storage.storage.fileCount }}</el-descriptions-item>
          <el-descriptions-item label="正在录制">{{ storage.storage.activeRecordings }}</el-descriptions-item>
          <el-descriptions-item label="保留期限">{{ storage.retentionDays ? storage.retentionDays + ' 天' : '无限期' }}</el-descriptions-item>
          <el-descriptions-item label="自动清理">{{ storage.cleanupEnabled ? '已启用' : '已关闭' }}</el-descriptions-item>
          <el-descriptions-item label="本批到期录像">{{ storage.candidateSessionIds.length }}</el-descriptions-item>
        </el-descriptions>
      </div>
      <template #footer><el-button :loading="storageLoading" @click="loadStorage">刷新状态</el-button><el-button @click="storageDialog = false">关闭</el-button></template>
    </el-dialog>
  </div>
</template>
<script setup name="FortressAudit">
import { ElMessageBox } from 'element-plus'
import { auditSessions } from '@/api/fortress/lists'
import * as ssh from '@/api/fortress/ssh'
import * as database from '@/api/fortress/database'
import { databaseReplayCast } from './databaseReplay.js'
import * as desktop from '@/api/fortress/desktop'
import { checkPermi } from '@/utils/permission'
import useUserStore from '@/store/modules/user'
import CastPlayer from '../components/CastPlayer.vue'
import DesktopReplay from '../components/DesktopReplay.vue'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import ProtocolFilter from '../components/ProtocolFilter.vue'
import { useRemoteList } from '../usePagination'
const route = useRoute(), user = useUserStore()
const { fortress_audit_phase, fortress_audit_outcome } = useDict('fortress_audit_phase', 'fortress_audit_outcome')
const { query, page, pageSize, total, rows, loading, load, reset } = useRemoteList(auditSessions, { protocol: route.query.protocol || '' })
const apis = { ssh, database, desktop }
const states = { CONNECTING: '连接中', ACTIVE: '进行中', CLOSED: '已结束', FAILED: '失败' }
const sessionTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23'
})
const formatTime = (row, column, value) => value ? sessionTime.format(new Date(value)) : '—'
const replayStates = { ssh: ['READY', 'INTERRUPTED'], desktop: ['READY', 'RECOVERED'], database: ['AUDIT_REPLAY'] }
const canReplay = row => replayStates[row.source]?.includes(row.recordingState)
async function loadDatabaseRecording(id) {
  const { data } = await database.databaseReplay(id)
  return databaseReplayCast(data)
}
const canClose = row => ['CONNECTING', 'ACTIVE'].includes(row.state) && (String(row.userId) === String(user.id) && checkPermi(['fortress:target:list']) || checkPermi([`fortress:${row.source}:close`]))
const drawer = ref(false), selected = ref(), events = ref([]), eventsLoading = ref(false), hasMore = ref(false)
const showRawEvents = ref(false)
const groupCommands = computed(() => selected.value?.source !== 'desktop' && !showRawEvents.value)
const groupedSsh = computed(() => selected.value?.source === 'ssh' && groupCommands.value)
function formatOutput(row) {
  const output = row.replyText ?? ''
  return groupedSsh.value ? output.replace(/\r\n\r?/g, '\n') : output
}
let eventGeneration = 0
async function showEvents(row) { selected.value = row; showRawEvents.value = false; drawer.value = true; await reloadEvents() }
async function reloadEvents() { eventGeneration++; events.value = []; hasMore.value = false; await moreEvents() }
async function moreEvents() {
  const current = eventGeneration, session = selected.value, grouped = groupCommands.value
  eventsLoading.value = true
  try {
    const fetchEvents = apis[session.source][session.source === 'ssh' ? 'sshEvents' : session.source === 'database' ? 'databaseEvents' : 'desktopEvents']
    const { data } = await fetchEvents(session.id, events.value.at(-1)?.id || 0, grouped)
    if (current === eventGeneration) {
      events.value.push(...(grouped ? data.items : data))
      hasMore.value = grouped ? data.hasMore : data.length === 200
    }
  } finally { if (current === eventGeneration) eventsLoading.value = false }
}
const player = ref(false), playing = ref(), startAt = ref(0)
function play(row, time = 0) { playing.value = row; startAt.value = time; player.value = true }
async function close(row) {
  await ElMessageBox.confirm(`关闭 ${row.assetName} 的 ${row.accountName} 会话？` + (row.source === 'database' ? '正在执行的写操作需要在目标侧核实结果。' : ''), '关闭会话')
  await apis[row.source][row.source === 'ssh' ? 'closeSsh' : row.source === 'database' ? 'closeDatabase' : 'closeDesktop'](row.id); await load()
}
const canViewStorage = checkPermi(['fortress:ssh:storage'])
const storageDialog = ref(false), storageLoading = ref(false), storageError = ref(false), storage = ref()
const storageStates = { NORMAL: '正常', WARNING: '接近容量阈值', BLOCKED: '达到容量限制', UNAVAILABLE: '不可用' }
const bytes = value => `${(Number(value) / 1024 / 1024).toFixed(1)} MiB`
async function showStorage() { storageDialog.value = true; await loadStorage() }
async function loadStorage() { storageLoading.value = true; storageError.value = false; try { storage.value = (await ssh.sshStorage()).data } catch { storage.value = undefined; storageError.value = true } finally { storageLoading.value = false } }
watch(() => route.query.protocol, value => { query.protocol = value || '' })
onBeforeUnmount(() => { eventGeneration++ })
onMounted(load)
</script>
<style scoped>
.audit-text{white-space:pre-wrap;overflow-wrap:anywhere;max-height:180px;overflow:auto;font-size:12px}
.audit-terminal-output{white-space:pre;overflow-wrap:normal}
.audit-replay-note{margin:0 0 12px;color:var(--pg-muted);font-size:13px}
</style>
