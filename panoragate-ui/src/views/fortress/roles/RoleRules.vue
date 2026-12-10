<template>
  <section class="authorization-panel" aria-label="角色规则组">
    <div class="pg-list-toolbar">
      <div class="pg-list-filters">
        <el-input v-model="ruleKeyword" clearable prefix-icon="Search" placeholder="搜索规则组" aria-label="搜索已绑定规则组" />
      </div>
      <div class="panel-actions">
        <el-button icon="Refresh" :loading="rulesLoading" @click="loadRules">刷新</el-button>
        <el-button v-if="canEdit" type="primary" icon="Plus" :disabled="rulesLoading || rulesError" @click="openRuleDrawer">绑定规则组</el-button>
      </div>
    </div>

    <ListTable v-loading="rulesLoading" :data="ruleRows" row-key="groupId" :empty-text="rulesError ? '规则组加载失败，请刷新重试' : ruleEmptyText">
      <el-table-column prop="groupName" label="规则组" min-width="200" show-overflow-tooltip />
      <el-table-column prop="ruleCount" label="启用规则数" width="120" />
      <el-table-column label="状态" width="88">
        <template #default="{ row }"><el-tag :type="row.groupEnabled ? 'success' : 'info'" size="small">{{ row.groupEnabled ? '启用' : '停用' }}</el-tag></template>
      </el-table-column>
      <el-table-column v-if="canEdit" label="操作" width="84" fixed="right">
        <template #default="{ row }"><el-button link type="danger" :disabled="ruleSaving || rulesLoading || rulesError" @click="unbindGroup(row)">解绑</el-button></template>
      </el-table-column>
    </ListTable>
    <ListPagination v-model:page="rulePage" v-model:page-size="ruleSize" :total="ruleCount" />

    <el-drawer v-model="ruleDrawer" title="绑定规则组" size="min(560px, 96vw)" append-to-body destroy-on-close
      :close-on-click-modal="false" :close-on-press-escape="!ruleSaving" :show-close="!ruleSaving">
      <div class="drawer-content">
        <p class="drawer-tip">只显示未绑定且包含启用规则的启用组。</p>
        <el-input v-model="groupKeyword" clearable prefix-icon="Search" placeholder="搜索规则组" aria-label="搜索可绑定规则组" />
        <div v-loading="groupsLoading" class="group-options">
          <el-checkbox-group v-model="pendingGroupIds" :disabled="ruleSaving" aria-label="可绑定规则组">
            <div v-for="group in groupRows" :key="group.id" class="group-option">
              <el-checkbox :value="group.id">
                <span class="group-option-main">{{ group.groupName }}</span>
                <span class="group-option-meta">{{ group.enabledRuleCount }} 条启用规则</span>
              </el-checkbox>
            </div>
          </el-checkbox-group>
          <el-empty v-if="!groupsLoading && !groupRows.length" :description="groupsError ? '规则组加载失败' : groupOptions.length ? '没有匹配的规则组' : '暂无可绑定的规则组'" :image-size="64">
            <el-button v-if="groupsError" @click="loadGroups">重试</el-button>
          </el-empty>
        </div>
        <ListPagination v-model:page="groupPage" v-model:page-size="groupSize" :total="groupCount" />
      </div>
      <template #footer>
        <div class="drawer-footer">
          <span>已选 {{ pendingGroupIds.length }} 组</span>
          <div>
            <el-button :disabled="ruleSaving" @click="ruleDrawer = false">取消</el-button>
            <el-button type="primary" :loading="ruleSaving" :disabled="groupsLoading || groupsError || !pendingGroupIds.length" @click="saveRules">确认绑定</el-button>
          </div>
        </div>
      </template>
    </el-drawer>
  </section>
</template>

<script setup>
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import { useClientPagination } from '../usePagination'

const props = defineProps({ roleId: { type: [Number, String], required: true }, canEdit: Boolean })
const bindings = ref([]), availableGroups = ref([]), pendingGroupIds = ref([])
const rulesLoading = ref(false), rulesError = ref(false), groupsLoading = ref(false), groupsError = ref(false), ruleSaving = ref(false), ruleDrawer = ref(false)
const ruleKeyword = ref(''), groupKeyword = ref('')
const boundGroupIds = computed(() => new Set(bindings.value.map(group => group.groupId)))
const groupOptions = computed(() => availableGroups.value.filter(group =>
  group.enabled && group.enabledRuleCount > 0 && !boundGroupIds.value.has(group.id)))
const filteredBindings = computed(() => filterGroups(bindings.value, ruleKeyword.value))
const filteredGroups = computed(() => filterGroups(groupOptions.value, groupKeyword.value))
const { page: rulePage, pageSize: ruleSize, total: ruleCount, pageRows: ruleRows } = useClientPagination(filteredBindings, [ruleKeyword])
const { page: groupPage, pageSize: groupSize, total: groupCount, pageRows: groupRows } = useClientPagination(filteredGroups, [groupKeyword])
const ruleEmptyText = computed(() => ruleKeyword.value.trim() ? '没有匹配的规则组' : '暂无绑定规则组')

function filterGroups(groups, keyword) {
  const term = keyword.trim().toLowerCase()
  return groups.filter(group => group.groupName.toLowerCase().includes(term))
}

async function loadRules() {
  rulesLoading.value = true
  rulesError.value = false
  try {
    const { data } = await api.roleRuleGroups(props.roleId)
    bindings.value = data || []
  } catch {
    rulesError.value = true
  } finally {
    rulesLoading.value = false
  }
}

async function loadGroups() {
  groupsLoading.value = true
  groupsError.value = false
  availableGroups.value = []
  try {
    const { data } = await api.listRuleGroups()
    availableGroups.value = data || []
  } catch {
    groupsError.value = true
  } finally {
    groupsLoading.value = false
  }
}

function openRuleDrawer() {
  pendingGroupIds.value = []
  groupKeyword.value = ''
  groupPage.value = 1
  ruleDrawer.value = true
  loadGroups()
}

async function saveRules() {
  if (ruleSaving.value || groupsLoading.value || groupsError.value || !pendingGroupIds.value.length) return
  ruleSaving.value = true
  try {
    await api.addRoleRuleGroups(props.roleId, pendingGroupIds.value)
    ElMessage.success('规则组已绑定')
    ruleDrawer.value = false
    await loadRules()
  } catch {
    // The shared request handler displays the service error.
  } finally {
    ruleSaving.value = false
  }
}

async function unbindGroup(group) {
  if (ruleSaving.value || rulesError.value) return
  ruleSaving.value = true
  try {
    const confirmed = await ElMessageBox.confirm(`解除当前角色与“${group.groupName}”的绑定？`, '解绑规则组', { type: 'warning' }).catch(() => false)
    if (!confirmed) return
    await api.removeRoleRuleGroup(props.roleId, group.groupId)
    await loadRules()
  } catch {
  } finally {
    ruleSaving.value = false
  }
}

onMounted(loadRules)
</script>

<style scoped>
.authorization-panel { min-width: 0; }
.panel-actions, .drawer-footer { display: flex; align-items: center; gap: 8px; }
.drawer-tip { margin: 6px 0 0; color: var(--pg-muted); font-size: 12px; }
.panel-actions { flex-wrap: wrap; justify-content: flex-end; margin-inline-start: auto; }
.drawer-content { display: flex; flex-direction: column; gap: 12px; height: 100%; }
.group-options { flex: 1; min-height: 0; overflow: auto; border: 1px solid var(--pg-border); border-radius: 6px; }
.group-option { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 10px 12px; }
.group-option + .group-option { border-top: 1px solid var(--pg-border); }
.group-option :deep(.el-checkbox) { min-width: 0; flex: 1; margin-right: 0; }
.group-option :deep(.el-checkbox__label) { display: inline-flex; flex-direction: column; gap: 3px; min-width: 0; }
.group-option-main { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.group-option-meta { color: var(--pg-muted); font-size: 12px; }
.drawer-footer { justify-content: space-between; }
</style>
