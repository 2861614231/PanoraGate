<template>
  <el-drawer v-model="visible" :title="`选择主机 · ${roleName}`" size="min(1040px, 98vw)" append-to-body
    :close-on-click-modal="false" :close-on-press-escape="!hostDialog">
    <div class="host-workspace" :class="{ 'with-groups': canReadGroups }">
      <aside v-if="canReadGroups" class="host-groups" aria-label="主机分组">
        <h3>主机分组</h3>
        <el-tree :data="groupNodes" :props="{ label: 'groupName' }" node-key="id" :current-node-key="group"
          :indent="14" default-expand-all highlight-current :expand-on-click-node="false" @node-click="node => group = node.id">
          <template #default="{ data }"><span class="group-label" :title="data.groupName">{{ data.groupName }}</span></template>
        </el-tree>
      </aside>
      <section class="host-picker" aria-label="可授权主机">
        <div class="pg-list-filters host-filters">
          <el-input v-model="keyword" clearable prefix-icon="Search" maxlength="100" placeholder="搜索主机名或 IP" aria-label="搜索主机名或 IP" />
          <el-select v-model="protocol" placeholder="全部协议" clearable aria-label="筛选主机协议" class="protocol-filter">
            <el-option v-for="item in protocols" :key="item" :value="item" :label="item.toUpperCase()" />
          </el-select>
        </div>

        <div class="host-table">
          <el-table v-loading="loading" :data="hosts" row-key="id" height="100%"
            :empty-text="failed ? '主机列表加载失败' : '没有匹配的可授权主机'">
            <el-table-column prop="assetName" label="主机名称" min-width="170" show-overflow-tooltip />
            <el-table-column label="IP 地址" min-width="170" show-overflow-tooltip>
              <template #default="{ row }">{{ row.addresses.join('、') }}</template>
            </el-table-column>
            <el-table-column label="协议" min-width="150" show-overflow-tooltip>
              <template #default="{ row }">{{ row.protocols.map(item => item.toUpperCase()).join('、') }}</template>
            </el-table-column>
            <el-table-column label="主机分组" min-width="110" show-overflow-tooltip>
              <template #default="{ row }">{{ row.assetGroupName || '未分组' }}</template>
            </el-table-column>
            <el-table-column label="操作" width="84" fixed="right">
              <template #default="{ row }">
                <el-button link type="primary" :aria-label="`授权 ${row.assetName}`" @click="authorize(row)">授权</el-button>
              </template>
            </el-table-column>
            <template v-if="failed" #empty>
              主机列表加载失败 <el-button link type="primary" @click="loadHosts">重试</el-button>
            </template>
          </el-table>
        </div>
        <ListPagination v-model:page="page" v-model:page-size="pageSize" :total="total" />
      </section>
    </div>
  </el-drawer>

  <GrantHostDialog v-if="hostDialog && selectedHost" v-model="hostDialog" :host="selectedHost"
    :role-id="roleId" :grants="grants" :preferred-protocol="protocol" @saved="emit('saved', roleId)" />
</template>

<script setup>
import * as api from '@/api/fortress'
import ListPagination from '../components/ListPagination.vue'
import { ALL_HOSTS, UNGROUPED, buildGroupTree } from '../assets/hostGroups'
import GrantHostDialog from './GrantHostDialog.vue'

const props = defineProps({
  roleId: { type: [Number, String], required: true },
  roleName: { type: String, required: true },
  grants: { type: Array, required: true },
  canReadGroups: Boolean
})
const visible = defineModel({ type: Boolean, required: true })
const emit = defineEmits(['saved'])
const protocols = ['ssh', 'rdp', 'vnc', 'mysql', 'postgresql', 'redis']
const groups = ref([]), hosts = ref([]), selectedHost = ref(null)
const hostDialog = ref(false), loading = ref(false), failed = ref(false)
const keyword = ref(''), protocol = ref(''), group = ref(ALL_HOSTS)
const page = ref(1), pageSize = ref(20), total = ref(0)
const groupNodes = computed(() => [
  { id: ALL_HOSTS, groupName: '全部分组' }, ...buildGroupTree(groups.value), { id: UNGROUPED, groupName: '未分组' }
])

let requestId = 0, searchTimer
async function loadHosts() {
  clearTimeout(searchTimer)
  const request = ++requestId
  loading.value = true
  failed.value = false
  hosts.value = []
  try {
    const { data } = await api.grantCandidates({ keyword: keyword.value.trim(), protocol: protocol.value,
      group: group.value === ALL_HOSTS ? '' : group.value, pageNum: page.value, pageSize: pageSize.value })
    if (request !== requestId) return
    hosts.value = data.items
    total.value = data.total
    const lastPage = Math.max(1, Math.ceil(data.total / pageSize.value))
    if (page.value > lastPage) page.value = lastPage
  } catch {
    if (request === requestId) failed.value = true
  } finally {
    if (request === requestId) loading.value = false
  }
}

function resetPage() {
  if (page.value === 1) loadHosts()
  else page.value = 1
}

function authorize(host) {
  selectedHost.value = host
  hostDialog.value = true
}

watch(page, loadHosts)
watch([protocol, group, pageSize], resetPage)
watch(keyword, () => {
  requestId++
  clearTimeout(searchTimer)
  loading.value = true
  hosts.value = []
  searchTimer = setTimeout(resetPage, 250)
})
onMounted(() => {
  loadHosts()
  if (props.canReadGroups) api.listHostGroups().then(({ data }) => { groups.value = data || [] }).catch(() => {})
})
onBeforeUnmount(() => { requestId++; clearTimeout(searchTimer) })
</script>

<style scoped>
.host-workspace { display: grid; grid-template-columns: minmax(0, 1fr); height: 100%; min-height: 0; gap: 14px; }
.host-workspace.with-groups { grid-template-columns: 170px minmax(0, 1fr); }
.host-groups { display: flex; flex-direction: column; min-height: 0; padding: 8px; border: 1px solid var(--pg-border); border-radius: 6px; }
.host-groups h3 { margin: 4px 8px 10px; font-size: 13px; }
.host-groups :deep(.el-tree) { min-height: 0; overflow: auto; background: transparent; }
.host-groups :deep(.el-tree-node__content) { height: 32px; border-radius: 4px; }
.host-groups :deep(.el-tree-node.is-current > .el-tree-node__content) { color: var(--el-color-primary); background: var(--pg-accent-soft); }
.group-label { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.host-picker { display: flex; flex-direction: column; min-width: 0; min-height: 0; gap: 12px; }
.host-filters > .el-input { width: 230px; }
.protocol-filter { width: 120px; }
.host-table { flex: 1; min-height: 0; }
.host-picker :deep(.pg-pagination) { padding-top: 0; }
@media (max-width: 600px) {
  .host-workspace.with-groups { grid-template-columns: minmax(0, 1fr); grid-template-rows: auto minmax(0, 1fr); }
  .host-groups :deep(.el-tree) { max-height: 124px; }
  .host-filters > .el-input { width: 100%; }
  .host-filters > .el-select { flex: 1; min-width: 0; }
}
</style>
