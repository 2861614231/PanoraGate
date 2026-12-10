<template>
  <section class="pg-host-sidebar account-asset-picker" aria-label="选择资产">
    <header class="pg-host-sidebar-header">
      <h2>资产<span v-if="counts">（{{ counts.all }}）</span><span v-else-if="!failed && !loading">（{{ total }}）</span></h2>
      <router-link v-if="groupManagementAvailable" class="account-group-link" :to="{ name: 'FortressAssets' }">
        <el-icon aria-hidden="true"><Folder /></el-icon>分组管理
      </router-link>
    </header>
    <div class="account-picker-filters">
      <el-input v-model="keyword" clearable prefix-icon="Search" maxlength="100" placeholder="搜索资产名称或 IP"
        aria-label="搜索资产名称或 IP" @keyup.enter="loadPage" />
      <el-radio-group v-if="statusAvailable" v-model="status" class="account-picker-status" aria-label="资产启用状态">
        <el-radio-button v-for="item in statusOptions" :key="item.value" :value="item.value">
          {{ item.label }}<template v-if="counts"> ({{ counts[item.value] }})</template>
        </el-radio-button>
      </el-radio-group>
      <el-select v-model="group" filterable placeholder="全部分组" :empty-values="[null, undefined]" :loading="groupsLoading" aria-label="资产分组">
        <el-option label="全部分组" value="" />
        <el-option label="未分组" :value="UNGROUPED" />
        <el-option v-for="item in groupOptions" :key="item.id" :label="item.label" :value="item.id" />
      </el-select>
      <el-button v-if="groupsFailed" link type="primary" @click="loadGroups">重试加载分组</el-button>
    </div>
    <div ref="list" class="account-picker-list" v-loading="loading">
      <div v-if="failed" class="account-picker-message" role="alert">资产列表加载失败 <el-button link type="primary" @click="loadPage">重试</el-button></div>
      <div v-else-if="!items.length && !loading" class="account-picker-message" role="status">{{ emptyMessage }}</div>
      <ul v-else class="account-picker-rows">
        <li v-for="item in items" :key="item.id">
          <button type="button" class="account-picker-row" :aria-pressed="selectedId === item.id" @click="$emit('select', item)">
            <span class="account-picker-title">
              <span class="account-picker-dot" :class="{ 'is-disabled': !item.enabled }" :title="item.enabled ? '启用' : '停用'" />
              <strong :title="item.assetName">{{ item.assetName }}</strong>
              <span class="sr-only">{{ item.enabled ? '启用' : '停用' }}</span>
            </span>
            <el-icon class="account-picker-icon" aria-hidden="true"><Monitor /></el-icon>
            <span class="account-picker-address" :title="item.addresses.join(' · ')">{{ item.addresses[0] || '暂无 IP' }}<span v-if="item.addresses.length > 1"> +{{ item.addresses.length - 1 }}</span></span>
            <span class="account-picker-tags">
              <span v-if="item.assetGroupName" :title="item.assetGroupName">{{ item.assetGroupName }}</span>
              <span v-if="item.systemType" :title="systemLabel(item.systemType)">{{ systemLabel(item.systemType) }}</span>
            </span>
          </button>
        </li>
      </ul>
    </div>
    <nav v-if="!failed && total > 0" class="account-picker-pages" aria-label="资产分页">
      <span aria-live="polite">共 {{ total }} 台</span>
      <el-pagination v-if="pageCount > 1" size="small" background layout="prev, pager, next" :current-page="page"
        :page-size="pageSize" :pager-count="5" :total="total" :disabled="loading" @update:current-page="goToPage" />
    </nav>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { listAccountAssets, listHostGroups } from '@/api/fortress'
import { checkPermi } from '@/utils/permission'
import { groupPaths, UNGROUPED } from '../assets/hostGroups.js'
import { systemTypeLabel } from '../assets/systemTypes.js'

const props = defineProps({ selectedId: String, systemTypes: { type: Array, required: true } })
const emit = defineEmits(['select'])
const router = useRouter()
const groupManagementAvailable = computed(() => checkPermi(['fortress:asset:list', 'fortress:asset:edit']) && router.hasRoute('FortressAssets'))
const keyword = ref(''), group = ref(''), status = ref('all'), page = ref(1), total = ref(0), counts = ref(null)
const statusAvailable = ref(false)
const items = ref([]), loading = ref(false), failed = ref(false), list = ref()
const groups = ref([]), groupsLoading = ref(false), groupsFailed = ref(false)
const pageSize = 10
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const groupOptions = computed(() => Array.from(groupPaths(groups.value), ([id, label]) => ({ id, label })))
const statusOptions = [{ value: 'all', label: '全部' }, { value: 'enabled', label: '启用' }, { value: 'disabled', label: '停用' }]
const emptyMessage = computed(() => keyword.value.trim() || group.value || status.value !== 'all' ? '没有匹配的资产' : '暂无资产')
const systemLabel = value => systemTypeLabel(props.systemTypes, value)
let requestId = 0, searchTimer

async function loadPage() {
  clearTimeout(searchTimer)
  const current = ++requestId
  loading.value = true
  failed.value = false
  const enabled = status.value === 'all' ? undefined : status.value === 'enabled'
  try {
    const { data } = await listAccountAssets({ keyword: keyword.value.trim(), group: group.value, enabled, pageNum: page.value, pageSize })
    if (current !== requestId) return
    total.value = data.total
    counts.value = Number.isFinite(data.enabledCount) && Number.isFinite(data.disabledCount)
      ? { all: data.enabledCount + data.disabledCount, enabled: data.enabledCount, disabled: data.disabledCount } : null
    statusAvailable.value = !!counts.value
    if (page.value > pageCount.value) { goToPage(pageCount.value); return }
    items.value = data.items || []
    if (!props.selectedId && items.value.length) emit('select', items.value[0])
  } catch {
    if (current === requestId) { items.value = []; counts.value = null; failed.value = true }
  } finally {
    if (current === requestId) loading.value = false
  }
}
function goToPage(next) {
  page.value = next
  if (list.value) list.value.scrollTop = 0
  void loadPage()
}
async function loadGroups() {
  groupsLoading.value = true
  groupsFailed.value = false
  try { groups.value = (await listHostGroups()).data || [] }
  catch { groupsFailed.value = true }
  finally { groupsLoading.value = false }
}
watch([keyword, group, status], ([search, selectedGroup], [previousSearch, previousGroup]) => {
  ++requestId
  clearTimeout(searchTimer)
  page.value = 1
  items.value = []
  if (list.value) list.value.scrollTop = 0
  if (search !== previousSearch || selectedGroup !== previousGroup) counts.value = null
  failed.value = false
  loading.value = true
  if (search === previousSearch) void loadPage()
  else searchTimer = setTimeout(loadPage, 250)
})
onMounted(() => { void loadPage(); void loadGroups() })
onBeforeUnmount(() => { ++requestId; clearTimeout(searchTimer) })
</script>

<style scoped>
.account-asset-picker { display: flex; flex-direction: column; min-height: 0; overflow: hidden; }
.pg-host-sidebar-header { flex: none; }
.pg-host-sidebar-header h2 span { font-size: 12px; font-variant-numeric: tabular-nums; }
.account-group-link { display: inline-flex; align-items: center; gap: 4px; color: var(--el-color-primary); font-size: 12px; white-space: nowrap; }
.account-group-link:hover { text-decoration: underline; }
.account-picker-filters { display: grid; gap: 8px; padding: 8px; }
.account-picker-filters .el-select { width: 100%; }
.account-picker-status { display: flex; flex-wrap: nowrap; }
.account-picker-status :deep(.el-radio-button) { flex: 1 1 auto; min-width: 0; }
.account-picker-status :deep(.el-radio-button__inner) { width: 100%; padding-inline: 3px; font-size: 11px; font-variant-numeric: tabular-nums; }
.account-picker-list { flex: 1 1 auto; min-height: 88px; overflow-y: auto; overscroll-behavior: contain; scrollbar-width: thin; }
.account-picker-rows { display: grid; gap: 2px; list-style: none; padding: 0 8px 8px; margin: 0; }
.account-picker-row { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: center; gap: 3px 8px; width: 100%;
  padding: 7px 8px; text-align: left; color: var(--pg-text); background: transparent; border: 0; border-radius: 4px; cursor: pointer; }
.account-picker-row:hover { background: var(--pg-hover); }
.account-picker-row[aria-pressed='true'] { background: var(--pg-accent-soft); color: var(--el-color-primary); }
.account-picker-row:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: -2px; }
.account-picker-title { display: flex; align-items: center; gap: 6px; min-width: 0; }
.account-picker-title strong, .account-picker-address, .account-picker-tags > span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.account-picker-title strong { font-size: 13px; font-weight: 650; }
.account-picker-dot { flex: none; width: 7px; height: 7px; border-radius: 50%; background: var(--el-color-success); }
.account-picker-dot.is-disabled { background: var(--el-color-danger); }
.account-picker-icon { color: var(--pg-muted); font-size: 16px; }
.account-picker-address, .account-picker-tags { grid-column: 1 / -1; margin-left: 13px; color: var(--pg-muted); }
.account-picker-address { font-size: 12px; font-variant-numeric: tabular-nums; }
.account-picker-tags { display: flex; flex-wrap: wrap; gap: 4px; }
.account-picker-tags:empty { display: none; }
.account-picker-tags > span { max-width: 100%; padding: 2px 5px; border-radius: 3px; background: var(--pg-subtle); font-size: 11px; }
.account-picker-message { padding: 20px 12px; color: var(--pg-muted); text-align: center; }
.account-picker-pages { flex: none; display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 4px; min-height: 40px; padding: 7px 10px;
  border-top: 1px solid var(--pg-border); color: var(--pg-muted); font-size: 11px; white-space: nowrap; }
.account-picker-pages :deep(.el-pagination) { gap: 0; padding: 0; }
.account-picker-pages :deep(.el-pagination button), .account-picker-pages :deep(.el-pager li) { min-width: 20px; margin: 0; }
.sr-only { position: absolute; width: 1px; height: 1px; padding: 0; margin: -1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
@media (max-width: 800px) { .account-picker-list { max-height: min(240px, 30dvh); } }
</style>
