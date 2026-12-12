<template>
  <div class="asset-grant-details">
    <div v-if="canEdit" class="details-hint">
      <span>有勾为已授权，点击标签可授权或撤销；撤销后可在原位重新授权。</span>
      <span v-if="loading" role="status">正在加载可选账号…</span>
      <span v-else-if="loadError" role="status">部分可选账号未加载。<el-button link type="primary" @click="loadAccounts">重试</el-button></span>
    </div>
    <el-table :data="rows" size="small" row-key="protocol" max-height="280" class="asset-detail-table">
      <el-table-column label="协议" width="112">
        <template #default="{ row }"><el-tag size="small">{{ row.protocol.toUpperCase() }}</el-tag></template>
      </el-table-column>
      <el-table-column label="授权账号" min-width="180">
        <template #default="{ row }">
          <div v-if="row.tags.length" class="account-tags">
            <component :is="canEdit ? 'button' : 'span'" v-for="tag in row.tags" :key="tag.key"
              class="account-tag" :class="{ 'is-granted': tag.granted }"
              :type="canEdit ? 'button' : undefined" :disabled="canEdit && disabled ? true : undefined"
              :aria-pressed="canEdit ? tag.granted : undefined" :aria-busy="pendingKey === tag.key || undefined"
              :title="canEdit ? `${tag.granted ? '撤销' : '授权'}：${tag.name}${tag.entry ? `（${tag.entry}）` : ''}` : undefined"
              @click.stop="canEdit && !disabled && emit('toggle', tag)">
              <el-icon v-if="pendingKey === tag.key" class="is-loading"><Loading /></el-icon>
              <el-icon v-else-if="tag.granted" aria-hidden="true"><Check /></el-icon>
              <el-icon v-else aria-hidden="true"><Plus /></el-icon>
              {{ tag.name }}<small v-if="tag.entry">{{ tag.entry }}</small>
            </component>
          </div>
          <span v-else class="no-accounts">{{ loading ? '加载中…' : loadError ? '暂无可显示的账号' : '暂无托管账号' }}</span>
        </template>
      </el-table-column>
    </el-table>
    <DesktopGrantEditor v-if="canEdit" :grants="grants" :protocol="protocolFilter" :disabled="disabled" @saved="emit('files-saved')" />
    <SftpGrantEditor v-if="canEdit && (!protocolFilter || protocolFilter === 'ssh')" :grants="grants" :disabled="disabled" @saved="emit('files-saved')" />
  </div>
</template>

<script setup>
import DesktopGrantEditor from './DesktopGrantEditor.vue'
import SftpGrantEditor from './SftpGrantEditor.vue'
import { Check, Loading, Plus } from '@element-plus/icons-vue'
import * as api from '@/api/fortress'
import { grantableEndpoints, protocolGrantRows } from './protocolGrantRows'

const props = defineProps({
  assetId: { type: String, required: true },
  grants: { type: Array, required: true },
  canEdit: Boolean,
  disabled: Boolean,
  protocolFilter: String,
  pendingKey: String,
  revision: Number
})
const emit = defineEmits(['toggle', 'files-saved'])
const endpoints = ref([]), accountsByEndpoint = ref(new Map())
const loading = ref(false), loadError = ref(false)
const rows = computed(() => protocolGrantRows(props.grants, endpoints.value, accountsByEndpoint.value, props.protocolFilter))

let requestId = 0
async function loadAccounts() {
  const request = ++requestId
  endpoints.value = []
  accountsByEndpoint.value = new Map()
  loadError.value = false
  loading.value = props.canEdit
  if (!props.canEdit) return
  try {
    const { data } = await api.getAsset(props.assetId)
    if (request !== requestId) return
    const activeEndpoints = grantableEndpoints(data)
    const activeIds = new Set(activeEndpoints.map(endpoint => endpoint.id))
    const grantedIds = new Set(props.grants.map(grant => grant.endpointId))
    endpoints.value = (data?.endpoints || [])
      .filter(endpoint => activeIds.has(endpoint.id) || grantedIds.has(endpoint.id))
      .map(endpoint => ({ ...endpoint, manualLoginAvailable: activeIds.has(endpoint.id) }))
    const results = await Promise.allSettled(activeEndpoints.map(endpoint => api.listAccounts(endpoint.id)))
    if (request !== requestId) return
    accountsByEndpoint.value = new Map(results.flatMap((result, index) =>
      result.status === 'fulfilled' ? [[activeEndpoints[index].id, result.value.data || []]] : []))
    loadError.value = results.some(result => result.status === 'rejected')
  } catch {
    if (request === requestId) loadError.value = true
  } finally {
    if (request === requestId) loading.value = false
  }
}

watch(() => [props.assetId, props.canEdit, props.revision], loadAccounts, { immediate: true })
onBeforeUnmount(() => { requestId++ })
</script>

<style scoped>
.asset-grant-details { padding: 10px 18px 10px 46px; background: var(--pg-subtle); }
.details-hint { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 6px; color: var(--pg-muted); font-size: 12px; }
.asset-detail-table { --el-table-bg-color: transparent; --el-table-tr-bg-color: transparent; }
.account-tags { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; padding: 2px 0; }
.account-tag { display: inline-flex; align-items: center; gap: 4px; max-width: 100%; padding: 2px 8px; border: 1px solid var(--pg-border); border-radius: 4px; background: var(--pg-surface); color: var(--pg-muted); font: inherit; line-height: 1.5; overflow-wrap: anywhere; }
.account-tag.is-granted { border-color: transparent; color: var(--el-color-primary); background: var(--pg-accent-soft); }
button.account-tag:not(:disabled) { cursor: pointer; }
button.account-tag:hover:not(:disabled), button.account-tag:focus-visible { border-color: var(--el-color-primary); }
button.account-tag:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 1px; }
button.account-tag:disabled { cursor: wait; }
.account-tag .el-icon, .account-tag small { flex-shrink: 0; }
.account-tag small, .no-accounts { color: var(--pg-muted); }
@media (max-width: 600px) {
  .asset-grant-details { padding-inline: 10px; }
}
</style>
