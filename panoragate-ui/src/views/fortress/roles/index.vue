<template>
  <div class="app-container pg-page">
    <div class="pg-page-body pg-directory-layout grant-workspace">
      <DirectorySidebar v-model:keyword="roleKeyword" title="角色" :items="roles" item-key="roleId" label-key="roleName"
        :selected-id="roleId" :loading="rolesLoading" :failed="rolesError" :can-edit="canEdit"
        @select="roleId = $event.roleId" @add="editRole()" @refresh="loadRoles()" @action="handleRoleAction">
        <template #icon><UserFilled /></template>
        <template #meta="{ item }"><small v-if="item.status !== '0'">停用</small></template>
      </DirectorySidebar>

      <main class="grant-main">
        <template v-if="activeRole">
          <el-tabs v-model="activeTab" class="grant-tabs" aria-label="角色授权类型" stretch>
            <el-tab-pane label="用户授权" name="users" lazy>
              <RoleMembers :key="activeRole.roleId" :role-id="activeRole.roleId" :can-edit="canEdit" />
            </el-tab-pane>
            <el-tab-pane label="资产授权" name="assets" lazy>
              <section class="authorization-panel assets-panel" aria-label="已授权资产">
                <div class="pg-list-toolbar">
                  <div class="pg-list-filters">
                    <el-input v-model="grantKeyword" clearable prefix-icon="Search" placeholder="搜索主机、IP 或账号" aria-label="搜索授权" />
                    <el-select v-model="assetGroupId" clearable filterable aria-label="筛选主机分组" placeholder="全部分组" class="asset-group-filter">
                      <el-option v-for="group in assetGroupOptions" :key="group.id" :label="group.name" :value="group.id" />
                    </el-select>
                    <el-select v-model="protocol" aria-label="筛选协议" placeholder="全部协议" class="protocol-filter">
                      <el-option label="全部协议" value="" />
                      <el-option v-for="item in protocols" :key="item" :label="item.toUpperCase()" :value="item" />
                    </el-select>
                  </div>
                  <div class="panel-actions">
                    <el-button icon="Refresh" :loading="grantsLoading" :disabled="quickGrantKey !== null" @click="refreshGrants">刷新</el-button>
                    <el-button v-if="canEdit" type="primary" icon="Plus" :disabled="grantsLoading || grantsError || quickGrantKey !== null" @click="grantDialog = true">添加授权</el-button>
                  </div>
                </div>
                <ListTable v-loading="grantsLoading" :data="grantRows" row-key="assetKey" :empty-text="grantEmptyText">
                  <el-table-column type="expand" width="46">
                    <template #default="{ row }">
                      <HostGrantDetails :key="`${roleId}:${row.assetKey}`" :asset-id="row.assetKey"
                        :grants="grantsByHost.get(row.assetKey) || []" :can-edit="canEdit" :protocol-filter="protocol"
                        :disabled="grantsLoading || grantsError || quickGrantKey !== null || grantDialog"
                        :pending-key="quickGrantKey" :revision="catalogRevision" @toggle="toggleAccountGrant(row, $event)" @files-saved="loadGrants()" />
                    </template>
                  </el-table-column>
                  <el-table-column label="主机" min-width="190" show-overflow-tooltip>
                    <template #default="{ row }">
                      <span class="grant-host">
                        <el-icon><Monitor /></el-icon>{{ row.assetName }}
                        <el-tag v-if="!row.grantCount" type="info" size="small" effect="plain">
                          {{ grantsByHost.has(row.assetKey) ? '当前筛选无授权' : '未授权' }}
                        </el-tag>
                      </span>
                    </template>
                  </el-table-column>
                  <el-table-column label="主机分组" min-width="140" show-overflow-tooltip>
                    <template #default="{ row }">{{ row.assetGroupName || '未分组' }}</template>
                  </el-table-column>
                  <el-table-column label="协议" min-width="150" show-overflow-tooltip>
                    <template #default="{ row }">{{ row.protocols.map(item => item.toUpperCase()).join('、') }}</template>
                  </el-table-column>
                  <el-table-column prop="accountCount" label="账号数" width="90" />
                  <el-table-column prop="grantCount" label="授权数" width="90" />
                </ListTable>
                <ListPagination v-model:page="page" v-model:page-size="pageSize" :total="total" />
              </section>
            </el-tab-pane>
            <el-tab-pane label="规则授权" name="rules" lazy>
              <RoleRules :key="activeRole.roleId" :role-id="activeRole.roleId" :can-edit="canEdit && canReadRules" />
            </el-tab-pane>
          </el-tabs>
        </template>
        <el-empty v-else-if="!rolesLoading" :description="rolesError ? '角色加载失败' : '选择角色后查看资源授权'" />
      </main>
    </div>

    <el-dialog v-model="roleDialog" :title="roleForm.id ? '编辑角色' : '新增角色'" width="min(500px, 94vw)" destroy-on-close>
      <el-form ref="roleFormRef" :model="roleForm" :rules="roleRules" :disabled="roleSaving" label-width="90px" @submit.prevent="submitRole">
        <el-form-item label="角色名" prop="roleName"><el-input v-model="roleForm.roleName" maxlength="128" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="roleForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="roleForm.remark" type="textarea" maxlength="500" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="roleSaving" @click="roleDialog = false">取消</el-button>
        <el-button type="primary" :loading="roleSaving" @click="submitRole">保存</el-button>
      </template>
    </el-dialog>

    <GrantPicker v-if="grantDialog && activeRole" v-model="grantDialog" :role-id="activeRole.roleId"
      :role-name="activeRole.roleName" :grants="grants" :can-read-groups="canReadGroups" @saved="loadGrants" />
  </div>
</template>

<script setup name="FortressRoles">
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress'
import { checkPermi } from '@/utils/permission'
import { useClientPagination } from '../usePagination'
import DirectorySidebar from '../components/DirectorySidebar.vue'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import GrantPicker from './GrantPicker.vue'
import HostGrantDetails from './HostGrantDetails.vue'
import { isLastHostGrant, keepVisibleHostRows } from './quickGrantState'
import RoleMembers from './RoleMembers.vue'
import RoleRules from './RoleRules.vue'

const canEdit = computed(() => checkPermi(['fortress:role:edit']))
const canReadGroups = computed(() => checkPermi(['fortress:asset:list']))
const canReadRules = computed(() => checkPermi(['fortress:rule:list']))
const roles = ref([]), roleId = ref(null), roleKeyword = ref('')
const rolesLoading = ref(false), rolesError = ref(false)
const grants = ref([]), grantKeyword = ref(''), protocol = ref('')
const assetGroupId = ref('')
const grantsLoading = ref(false), grantsError = ref(false), quickGrantKey = ref(null), catalogRevision = ref(0)
const retainedHosts = reactive(new Map()), hostOrder = ref(new Map())
const filterKey = computed(() => JSON.stringify([grantKeyword.value, protocol.value, assetGroupId.value]))
const roleDialog = ref(false), roleForm = ref({}), roleFormRef = ref(), roleSaving = ref(false)
const activeTab = ref('users'), grantDialog = ref(false)
const loadedGrantRole = ref(null)
const roleRules = { roleName: [{ required: true, whitespace: true, message: '请输入角色名', trigger: 'blur' }] }
const activeRole = computed(() => roles.value.find(role => role.roleId === roleId.value))
const protocols = computed(() => [...new Set(grants.value.map(row => row.protocol).filter(Boolean))].sort())
const assetGroupOptions = computed(() => [...new Map(grants.value.map(row => [row.assetGroupId || 'ungrouped', row.assetGroupName || '未分组']))]
  .map(([id, name]) => ({ id, name })))
const matchingGrants = computed(() => {
  const term = grantKeyword.value.trim().toLowerCase()
  return grants.value.filter(row => (!assetGroupId.value || (row.assetGroupId || 'ungrouped') === assetGroupId.value) &&
    (!protocol.value || row.protocol === protocol.value) &&
    [row.assetName, row.assetGroupName, row.ipAddress, row.account ?? '手动登录'].some(value => String(value ?? '').toLowerCase().includes(term)))
})
const grantsByHost = computed(() => {
  const grouped = new Map()
  for (const grant of grants.value) {
    if (!grouped.has(grant.fortressAssetId)) grouped.set(grant.fortressAssetId, [])
    grouped.get(grant.fortressAssetId).push(grant)
  }
  return grouped
})
const hostGroups = computed(() => {
  const grouped = new Map()
  for (const grant of matchingGrants.value) {
    const assetKey = grant.fortressAssetId
    if (!grouped.has(assetKey)) grouped.set(assetKey, {
      assetKey,
      assetName: grant.assetName,
      assetGroupName: grant.assetGroupName,
      protocols: new Set(),
      accounts: new Set(),
      grantCount: 0
    })
    const group = grouped.get(assetKey)
    group.protocols.add(grant.protocol)
    if (grant.accountId != null) group.accounts.add(grant.accountId)
    group.grantCount++
  }
  for (const [key, group] of grouped) {
    grouped.set(key, { ...group, protocols: [...group.protocols].filter(Boolean), accountCount: group.accounts.size })
  }
  return keepVisibleHostRows(grouped, retainedHosts, hostOrder.value)
})
const { page, pageSize, total, pageRows: grantRows } = useClientPagination(hostGroups, [roleId, grantKeyword, protocol, assetGroupId])
const grantEmptyText = computed(() => {
  if (grantsError.value) return '授权列表加载失败，请刷新重试'
  return grantKeyword.value.trim() || protocol.value || assetGroupId.value ? '没有匹配的授权' : '此角色暂无资源授权'
})

async function loadRoles(preferredId = roleId.value) {
  if (rolesLoading.value) return
  rolesLoading.value = true
  rolesError.value = false
  try {
    const { data } = await api.listRoles()
    roles.value = data || []
    roleId.value = roles.value.find(role => String(role.roleId) === String(preferredId))?.roleId ??
      roles.value.find(role => role.roleId === roleId.value)?.roleId ?? roles.value[0]?.roleId ?? null
  } catch {
    rolesError.value = true
  } finally {
    rolesLoading.value = false
  }
}

let grantsRequest = 0
async function loadGrants(id = roleId.value) {
  if (id !== roleId.value) return
  const request = ++grantsRequest
  grantsLoading.value = id != null
  grantsError.value = false
  if (id == null) return
  try {
    const { data } = await api.grants(id)
    if (request !== grantsRequest) return
    grants.value = data || []
    const assets = [...new Set(grants.value.map(grant => grant.fortressAssetId))]
    hostOrder.value = new Map(assets.map((key, index) => [key, index]))
    catalogRevision.value++
    loadedGrantRole.value = id
    resetEmptyFilters()
  } catch {
    if (request === grantsRequest) {
      grants.value = []
      loadedGrantRole.value = null
      grantsError.value = true
    }
  } finally {
    if (request === grantsRequest) grantsLoading.value = false
  }
}

async function refreshGrants() {
  const id = roleId.value
  await loadGrants(id)
  if (id === roleId.value && !grantsError.value) retainedHosts.clear()
}

watch(filterKey, () => retainedHosts.clear(), { flush: 'sync' })
watch(roleId, () => {
  grantsRequest++
  grantsLoading.value = false
  grantsError.value = false
  loadedGrantRole.value = null
  grantDialog.value = false
  grants.value = []
  retainedHosts.clear()
  hostOrder.value = new Map()
  grantKeyword.value = ''
  protocol.value = ''
  assetGroupId.value = ''
  if (activeTab.value === 'assets') loadGrants()
})

watch(activeTab, tab => {
  if (tab === 'assets' && !grantsLoading.value && loadedGrantRole.value !== roleId.value) loadGrants()
})

function editRole(role) {
  roleForm.value = role
    ? { id: role.roleId, roleName: role.roleName, enabled: role.status === '0', remark: role.remark }
    : { roleName: '', enabled: true, remark: '' }
  roleDialog.value = true
}

async function submitRole() {
  if (roleSaving.value) return
  roleSaving.value = true
  try {
    if (!await roleFormRef.value.validate().catch(() => false)) return
    const { id, ...payload } = roleForm.value
    const { data } = await api.saveRole(id, payload)
    roleDialog.value = false
    roleKeyword.value = ''
    await loadRoles(id ?? data?.roleId)
  } catch {
    // The shared request handler displays the service error.
  } finally {
    roleSaving.value = false
  }
}

async function handleRoleAction(action, role) {
  if (action === 'edit') return editRole(role)
  if (action !== 'delete') return
  const confirmed = await ElMessageBox.confirm(`删除角色“${role.roleName}”及其成员、授权？`, '删除角色', { type: 'warning' }).catch(() => false)
  if (!confirmed) return
  await api.deleteRole(role.roleId)
  await loadRoles()
}

function resetEmptyFilters() {
  if (protocol.value && !protocols.value.includes(protocol.value)) protocol.value = ''
  if (assetGroupId.value && !assetGroupOptions.value.some(group => group.id === assetGroupId.value)) assetGroupId.value = ''
}

async function toggleAccountGrant(host, tag) {
  const id = roleId.value
  if (id == null || !canEdit.value || grantsLoading.value || grantsError.value || quickGrantKey.value !== null || grantDialog.value) return
  const request = grantsRequest
  const filters = filterKey.value
  quickGrantKey.value = tag.key
  try {
    if (isLastHostGrant(grantsByHost.value.get(host.assetKey) || [], tag)) {
      const confirmed = await ElMessageBox.confirm(
        `确认关闭「${host.assetName}」该授权连接？`,
        '撤销最后一项授权', { type: 'warning', confirmButtonText: '确认撤销', cancelButtonText: '返回', autofocus: false, closeOnClickModal: false }
      ).catch(() => false)
      if (!confirmed || id !== roleId.value || request !== grantsRequest || filters !== filterKey.value || !canEdit.value) return
    }
    const { data } = await api.updateGrants(id, tag.endpointId, {
      manualLogin: tag.accountId == null ? !tag.granted : null,
      addAccountIds: tag.accountId != null && !tag.granted ? [tag.accountId] : [],
      removeAccountIds: tag.accountId != null && tag.granted ? [tag.accountId] : []
    })
    if (id !== roleId.value) return
    if (request === grantsRequest) {
      if (tag.granted && filters === filterKey.value) retainedHosts.set(host.assetKey, host)
      grants.value = [...grants.value.filter(grant => grant.endpointId !== tag.endpointId), ...data]
    } else {
      await loadGrants(id)
    }
    ElMessage.success(`${tag.name}：${tag.granted ? '已撤销授权' : '已授权'}`)
  } catch {
  } finally {
    quickGrantKey.value = null
  }
}

onMounted(() => loadRoles())
onBeforeUnmount(() => { grantsRequest++ })
</script>

<style scoped>
.grant-main { min-width: 0; }
.grant-tabs :deep(.el-tabs__item) { padding-inline: 12px; }
.authorization-panel { min-width: 0; }
.panel-actions { display: flex; align-items: center; gap: 8px; }
.panel-actions { flex-wrap: wrap; justify-content: flex-end; margin-inline-start: auto; }
.grant-host { display: flex; align-items: center; gap: 8px; }
.protocol-filter { width: 112px; }
.asset-group-filter { width: 150px; }
.grant-host .el-icon { color: var(--pg-muted); flex-shrink: 0; }
</style>
