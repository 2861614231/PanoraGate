<template>
  <div class="app-container pg-page">
    <div class="pg-page-body pg-host-layout">
    <aside class="pg-host-sidebar" aria-labelledby="host-groups-title">
      <header class="pg-host-sidebar-header">
        <h2 id="host-groups-title">主机分组</h2>
        <div class="host-group-actions">
          <el-button v-if="canEdit" text icon="Plus" title="新建分组" aria-label="新建分组" :disabled="groupsLoading" @click="createGroup(null)" />
          <el-button text icon="Refresh" title="刷新分组" aria-label="刷新分组" :loading="groupsLoading" @click="loadGroups" />
        </div>
      </header>
      <div class="pg-host-group-tree">
        <el-tree
          ref="groupTreeRef"
          :data="groupFilters"
          node-key="id"
          :props="{ label: 'groupName' }"
          :indent="14"
          highlight-current
          :current-node-key="selectedGroup"
          :expand-on-click-node="false"
          default-expand-all
          aria-label="主机分组"
          @node-click="item => selectedGroup = item.id"
        >
          <template #default="{ data }">
            <div class="host-group-row">
              <span class="host-group-name" :title="data.groupName">{{ data.groupName }}</span>
              <div v-if="canEdit && data.id !== ALL_HOSTS && data.id !== UNGROUPED" class="host-group-actions host-group-node-actions">
                <el-button text icon="Edit" title="重命名" :aria-label="`重命名 ${data.groupName}`" :disabled="groupsLoading" @click.stop="renameGroup(data)" />
                <el-button text icon="Delete" type="danger" title="删除分组" :aria-label="`删除 ${data.groupName}`" :disabled="groupsLoading" @click.stop="removeGroup(data)" />
                <el-button text icon="Plus" title="新建子组" :aria-label="`在 ${data.groupName} 下新建子组`" :disabled="groupsLoading" @click.stop="createGroup(data.id)" />
              </div>
            </div>
          </template>
        </el-tree>
      </div>
    </aside>
    <main class="host-list">
    <el-form inline class="pg-filter-form host-list-toolbar" @submit.prevent="load">
      <el-form-item label="主机 / IP"><el-input v-model="keyword" clearable prefix-icon="Search" placeholder="搜索主机名称或 IP" @keyup.enter="load" /></el-form-item>
      <el-form-item class="host-list-actions">
        <el-button icon="Search" @click="load">查询</el-button>
        <el-button v-if="canEdit" type="primary" icon="Plus" @click="editAsset()">新增主机</el-button>
      </el-form-item>
    </el-form>
    <ListTable :data="mainRows" v-loading="loading" row-key="id">
      <el-table-column label="主机名称" min-width="200"><template #default="{ row }"><div class="pg-identity"><span class="pg-identity-icon"><el-icon><Monitor /></el-icon></span><span><strong :title="row.assetName">{{ row.assetName }}</strong><small>{{ systemTypeLabel(systemTypes, row.systemType) }}</small></span></div></template></el-table-column>
      <el-table-column label="所属分组" min-width="145" show-overflow-tooltip><template #default="{ row }">{{ groupLabels.get(row.assetGroupId) || row.assetGroupName || '未分组' }}</template></el-table-column>
      
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
      <el-table-column prop="remark" label="备注" min-width="160" show-overflow-tooltip />
      <el-table-column label="操作" width="145" fixed="right"><template #default="{ row }">
        <el-button link type="primary" @click="editAsset(row)">{{ canEdit ? '编辑' : '详情' }}</el-button>
        <el-button v-if="canEdit" link type="danger" @click="removeAsset(row)">删除</el-button>
      </template></el-table-column>
    </ListTable>
    <ListPagination v-model:page="mainPage" v-model:page-size="mainSize" :total="mainTotal" />
    </main>
    <el-drawer v-model="drawer" :title="detail ? `${canEdit ? '编辑' : '查看'}主机 · ${detail.assetName}` : '新增主机'" size="min(920px, 96vw)" destroy-on-close>
      <el-tabs v-model="section" tab-position="left" class="host-sections">
        <el-tab-pane name="info" label="主机信息">
      <el-form ref="assetFormRef" :model="assetForm" :rules="assetRules" :disabled="!canEdit || saving" label-width="100px" @submit.prevent="submitAsset">
        <el-form-item label="主机名称" prop="assetName"><el-input v-model="assetForm.assetName" maxlength="128" /></el-form-item>
        <el-form-item label="所属分组"><el-tree-select v-model="assetForm.assetGroupId" :data="groupTree" :props="{ label: 'groupName' }" node-key="id" check-strictly clearable filterable placeholder="未分组" /></el-form-item>
        <el-form-item label="系统类型"><el-select v-model="assetForm.systemType" clearable :loading="systemTypeLoading" placeholder="请选择系统类型" :no-data-text="systemTypeError ? '字典加载失败' : '暂无启用的系统类型'"><el-option v-for="item in assetSystemTypes" :key="item.value" :label="item.label" :value="item.value" :disabled="item.disabled" /></el-select></el-form-item>
        <el-alert v-if="systemTypeError" :title="systemTypeError" type="error" :closable="false" show-icon><el-button link type="primary" @click="loadSystemTypes">重试</el-button></el-alert>
        <el-form-item label="主机 IP" prop="address">
          <el-input v-model="assetForm.address" maxlength="64" placeholder="IPv4 或 IPv6 地址" />
          <small v-if="originalInfo?.address && addressDirty" class="host-field-hint">更换主机 IP 后，请为新 IP 配置资源授权。</small>
        </el-form-item>
        <el-form-item label="主机协议" prop="protocols"><el-select v-model="assetForm.protocols" multiple placeholder="请选择主机协议"><el-option v-for="(_, protocol) in ports" :key="protocol" :value="protocol" :label="protocol.toUpperCase()" /></el-select></el-form-item>
        <el-form-item v-for="protocol in assetForm.protocols" :key="protocol" :label="`${protocol.toUpperCase()} 端口`" :prop="`ports.${protocol}`" :rules="portRules"><el-input-number v-model="assetForm.ports[protocol]" :min="1" :max="65535" :precision="0" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="assetForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="assetForm.remark" type="textarea" maxlength="500" /></el-form-item>
      </el-form>
      <div v-if="canEdit" class="info-actions"><el-button type="primary" :loading="saving" :disabled="systemTypeLoading || !infoDirty" @click="submitAsset">{{ detail ? '保存主机信息' : '保存并继续' }}</el-button></div>
        </el-tab-pane>
        <el-tab-pane v-if="canEdit && detail?.endpoints?.some(e => e.protocol === 'ssh')" name="ssh" label="SSH 设置" lazy>
          <section v-for="endpoint in detail.endpoints.filter(e => e.protocol === 'ssh')" :key="endpoint.id">
            <strong>SSH · {{ endpoint.overridePort ?? endpoint.sourcePort }}</strong>
            <SshSettings :endpoint-id="endpoint.id" :ips="detail.ips" />
          </section>
        </el-tab-pane>
        <el-tab-pane name="spec" label="规格配置" :disabled="!detail">
          <HostSpec v-if="detail && section === 'spec'" :key="detail.id" :asset-id="detail.id" :can-edit="canEdit" />
        </el-tab-pane>
        <el-tab-pane name="accounts" label="账号配置" :disabled="!detail">
          <HostAccounts v-if="detail && section === 'accounts' && canReadAccounts" :key="detail.id" :host="detail" />
          <el-empty v-else-if="!canReadAccounts" description="没有查看托管账号的权限" :image-size="70" />
        </el-tab-pane>
      </el-tabs>
    </el-drawer>
    </div>
  </div>
</template>
<script setup name="FortressAssets">
import { useClientPagination } from '../usePagination'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress'
import { getDicts } from '@/api/system/dict/data'
import { systemTypeDictionary, systemTypeOptions, systemTypeLabel, preserveSystemType, canSaveSystemType } from './systemTypes'
import HostAccounts from '../accounts/index.vue'
import SshSettings from '../components/SshSettings.vue'
import HostSpec from './HostSpec.vue'
import { ALL_HOSTS, UNGROUPED, buildGroupTree, descendants, groupPaths } from './hostGroups'
import { checkPermi } from '@/utils/permission'

const canEdit = computed(() => checkPermi(['fortress:asset:edit']))
const canReadAccounts = computed(() => checkPermi(['fortress:account:list']))
const ports = { ssh: 22, mysql: 3306, postgresql: 5432, redis: 6379, rdp: 3389, vnc: 5900 }
const rows = ref([]), keyword = ref(''), loading = ref(false), saving = ref(false)
const drawer = ref(false), detail = ref(null), section = ref('info'), opening = ref(false)
const assetForm = ref({}), assetFormRef = ref(), originalInfo = ref(null)
const groups = ref([]), selectedGroup = ref(ALL_HOSTS)
const groupTreeRef = ref(), groupsLoading = ref(false)
const groupTree = computed(() => buildGroupTree(groups.value))
const groupFilters = computed(() => [{ id: ALL_HOSTS, groupName: '全部主机' }, ...groupTree.value, { id: UNGROUPED, groupName: '未分组' }])
const groupLabels = computed(() => groupPaths(groups.value))
const selectedRealGroup = computed(() => groups.value.find(item => item.id === selectedGroup.value))
const visibleRows = computed(() => {
  if (selectedGroup.value === ALL_HOSTS) return rows.value
  if (selectedGroup.value === UNGROUPED) return rows.value.filter(item => !item.assetGroupId)
  const ids = descendants(groups.value, selectedGroup.value)
  return rows.value.filter(item => ids.has(item.assetGroupId))
})
const addressDirty = computed(() => assetForm.value.address?.trim() !== originalInfo.value?.address)
const protocolsDirty = computed(() => {
  const original = originalInfo.value
  const form = assetForm.value
  return !original || form.protocols.length !== original.protocols.length || form.protocols.some(protocol =>
    !original.protocols.includes(protocol) || form.ports[protocol] !== original.ports[protocol]
  )
})
const infoDirty = computed(() => !originalInfo.value || addressDirty.value || protocolsDirty.value ||
  ['assetName', 'systemType', 'assetGroupId', 'enabled', 'remark'].some(key => (assetForm.value[key] ?? '') !== (originalInfo.value[key] ?? '')))
const systemTypes = ref([]), systemTypeLoading = ref(false), systemTypeError = ref(''), originalSystemType = ref('')
const assetSystemTypes = computed(() => preserveSystemType(systemTypes.value, assetForm.value.systemType))
let systemTypeRequest
function loadSystemTypes() {
  if (systemTypeRequest) return systemTypeRequest
  systemTypeLoading.value = true
  systemTypeRequest = getDicts(systemTypeDictionary).then(response => {
    systemTypes.value = systemTypeOptions(response.data)
    systemTypeError.value = ''
  }).catch(() => {
    systemTypes.value = []
    systemTypeError.value = '系统类型字典加载失败'
  }).finally(() => { systemTypeLoading.value = false; systemTypeRequest = null })
  return systemTypeRequest
}
onMounted(loadSystemTypes)
onActivated(loadSystemTypes)
const required = [{ required: true, message: '请填写此项', trigger: 'blur' }]
const portRules = [{ required: true, type: 'number', min: 1, max: 65535, message: '请输入 1 至 65535 的端口', trigger: 'change' }]
const assetRules = { assetName: [{ required: true, whitespace: true, message: '请输入主机名称', trigger: 'blur' }], address: required, protocols: [{ type: 'array', required: true, min: 1, message: '至少选择一个主机协议', trigger: 'change' }] }
async function load() { loading.value = true; try { rows.value = (await api.listAssets(keyword.value)).data } finally { loading.value = false } }
async function loadGroups() {
  groupsLoading.value = true
  try {
    groups.value = (await api.listHostGroups()).data
    if (selectedGroup.value !== ALL_HOSTS && selectedGroup.value !== UNGROUPED && !selectedRealGroup.value) {
      selectedGroup.value = ALL_HOSTS
    }
  } finally {
    groupsLoading.value = false
  }
}
async function askName(title, inputValue = '') {
  return (await ElMessageBox.prompt('请输入分组名称', title, { inputValue, inputValidator: value => (value?.trim().length > 0 && value.trim().length <= 128) || '请输入 1 至 128 个字符' }).catch(() => null))?.value?.trim()
}
async function createGroup(parentId) {
  const groupName = await askName(parentId ? '新建子分组' : '新建主机分组')
  if (!groupName) return
  const { data } = await api.createHostGroup({ groupName, parentId })
  await loadGroups()
  selectedGroup.value = data.id
  await nextTick()
  groupTreeRef.value?.setCurrentKey(data.id, true)
}
async function renameGroup(group) {
  const groupName = await askName('重命名分组', group.groupName)
  if (!groupName || groupName === group.groupName) return
  await api.renameHostGroup(group.id, { groupName }); await loadGroups()
}
async function removeGroup(group) {
  if (!await ElMessageBox.confirm(`删除空分组“${group.groupName}”？`, '删除主机分组', { type: 'warning' }).catch(() => false)) return
  await api.deleteHostGroup(group.id)
  if (selectedGroup.value === group.id) selectedGroup.value = group.parentId || ALL_HOSTS
  await loadGroups()
}
function applyInfo(host) {
  originalSystemType.value = host.systemType || ''
  const endpointsByProtocol = new Map()
  for (const endpoint of host.endpoints) {
    if (!endpointsByProtocol.has(endpoint.protocol)) endpointsByProtocol.set(endpoint.protocol, endpoint)
  }
  const address = host.endpoints[0]?.defaultIp || host.ips[0]?.ipAddress || ''
  const savedPorts = Object.fromEntries([...endpointsByProtocol].map(([protocol, endpoint]) => [protocol, endpoint.overridePort ?? endpoint.sourcePort]))
  const info = {
    id: host.id, assetName: host.assetName, systemType: host.systemType || '', assetGroupId: host.assetGroupId || '',
    address, protocols: [...endpointsByProtocol.keys()], ports: { ...ports, ...savedPorts },
    enabled: host.enabled, remark: host.remark || ''
  }
  originalInfo.value = info
  assetForm.value = { ...info, protocols: [...info.protocols], ports: { ...info.ports } }
}
async function editAsset(row) {
  if (opening.value) return
  opening.value = true
  try {
    detail.value = row ? (await api.getAsset(row.id)).data : null
    if (detail.value) applyInfo(detail.value)
    else {
      originalSystemType.value = ''
      originalInfo.value = null
      assetForm.value = { assetName: '', systemType: '', assetGroupId: selectedRealGroup.value?.id || '', address: '', protocols: ['ssh'], ports: { ...ports }, enabled: true, remark: '' }
    }
    section.value = 'info'; drawer.value = true
  } finally { opening.value = false }
}
async function submitAsset() {
  if (!canEdit.value || saving.value || !infoDirty.value || systemTypeLoading.value) return
  saving.value = true
  try {
    if (!await assetFormRef.value.validate().catch(() => false)) return
    if (!canSaveSystemType(systemTypes.value, assetForm.value.systemType, originalSystemType.value)) {
      ElMessage.warning('请选择已启用的系统类型')
      return
    }
    const { id, assetName, systemType, assetGroupId, enabled, remark, address, protocols, ports: selectedPorts } = assetForm.value
    const payload = { assetName, systemType, assetGroupId: assetGroupId || '', enabled, remark }
    if (!id || addressDirty.value) payload.address = address.trim()
    if (!id || protocolsDirty.value) payload.endpoints = protocols.map(protocol => ({ protocol, port: selectedPorts[protocol] }))
    const { data } = await api.saveAsset(id, payload)
    detail.value = id ? (await api.getAsset(id)).data : data
    applyInfo(detail.value)
    ElMessage.success('主机信息已保存'); await load()
  } finally { saving.value = false }
}
async function removeAsset(row) {
  if (!await ElMessageBox.confirm(`删除主机“${row.assetName}”会同时删除 IP、入口、托管账号和相关授权。是否继续？`, '删除主机', { type: 'warning' }).catch(() => false)) return
  await api.deleteAsset(row.id); await load()
}
onMounted(() => { load(); loadGroups() })
const { page: mainPage, pageSize: mainSize, total: mainTotal, pageRows: mainRows } = useClientPagination(visibleRows, [keyword, selectedGroup])
</script>

<style scoped>
.host-group-row { display: flex; flex: 1; min-width: 0; align-items: center; padding-right: 4px; }
.host-group-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.host-group-actions { display: flex; flex-shrink: 0; align-items: center; gap: 2px; }
.host-group-actions :deep(.el-button) { width: 24px; height: 24px; margin: 0; padding: 0; }
.host-group-node-actions { display: none; color: var(--el-color-primary); }
.host-group-node-actions :deep(.el-button:not(.el-button--danger)) { color: var(--el-color-primary); }
.pg-host-group-tree :deep(.el-tree-node__content:hover) .host-group-node-actions,
.pg-host-group-tree :deep(.el-tree-node.is-current > .el-tree-node__content) .host-group-node-actions {
  display: flex;
}
.host-list, .host-sections :deep(.el-tabs__content) { min-width: 0; }
.host-list-toolbar { display: flex; align-items: center; flex-wrap: wrap; column-gap: 12px; }
.host-list-toolbar.el-form--inline > .el-form-item { min-width: 0; margin-inline-end: 0; }
.host-list-actions { margin-inline-start: auto; }
.host-sections :deep(.el-tabs__header.is-left) { margin-right: 18px; }
.host-sections :deep(.el-tabs__item.is-left) { justify-content: flex-start; padding: 0 16px; }
.info-actions { display: flex; justify-content: flex-end; }
.host-field-hint { color: var(--pg-muted); line-height: 1.5; margin-top: 4px; }
</style>
