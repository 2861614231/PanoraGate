<template>
  <div class="app-container pg-page">
    <div class="pg-page-body">
    <el-alert v-if="dictionaryError" :title="dictionaryError" type="error" :closable="false" show-icon><el-button link type="primary" @click="refreshDictionaries">重试</el-button></el-alert>
    <el-tabs v-model="activeTab" class="rule-tabs">
      <el-tab-pane label="规则组" name="groups">
        <div class="pg-directory-layout rule-group-workspace">
          <DirectorySidebar v-model:keyword="groupKeyword" title="规则组" :items="groups" label-key="groupName"
            :selected-id="selectedGroup?.id" :loading="loading" :failed="groupsError" :can-edit="canEdit"
            @select="selectGroup" @add="openGroup()" @refresh="loadGroups()" @action="handleGroupAction">
            <template #icon><Folder /></template>
            <template #meta="{ item }"><small v-if="!item.enabled">停用</small></template>
          </DirectorySidebar>
          <section class="pg-rule-detail" aria-label="规则项">
            <template v-if="selectedGroup">
              <div class="pg-rule-detail-heading">
                <div>
                  <h2>{{ selectedGroup.groupName }}<el-tag :type="selectedGroup.enabled ? 'success' : 'info'">{{ selectedGroup.enabled ? '启用' : '停用' }}</el-tag></h2>
                  <p>版本 {{ selectedGroup.revision }} · {{ selectedGroup.ruleCount }} 条规则</p>
                </div>
                <el-button v-if="canEdit" type="primary" icon="Plus" :disabled="saving" @click="openRule()">新增规则</el-button>
              </div>
              <ListTable :data="ruleRows" v-loading="ruleLoading" row-key="id" :empty-text="ruleError ? '规则项加载失败，请刷新规则组' : '该规则组暂无规则'">
                <el-table-column prop="ruleName" label="名称" min-width="180" />
                <el-table-column label="类型" width="150"><template #default="{ row }">{{ typeLabel(row.ruleType) }}</template></el-table-column>
                <el-table-column prop="priority" label="优先级" width="90" />
                <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
                <el-table-column label="规则配置" min-width="240" show-overflow-tooltip><template #default="{ row }">{{ contentSummary(row.ruleType, row.ruleContent) }}</template></el-table-column>
                <el-table-column v-if="canEdit" label="操作" width="140" fixed="right">
                  <template #default="{ row }">
                    <el-button link type="primary" :disabled="saving || !supportedRuleTypes.includes(row.ruleType)" @click="openRule(row)">编辑</el-button>
                    <el-button link type="danger" :disabled="saving" @click="removeRule(row)">删除</el-button>
                  </template>
                </el-table-column>
              </ListTable>
              <ListPagination v-model:page="rulePage" v-model:page-size="ruleSize" :total="ruleTotal" />
            </template>
            <el-empty v-else-if="!loading" :description="groupsError ? '规则组加载失败，请刷新重试' : '选择规则组后查看规则项'" :image-size="100" />
          </section>
        </div>
      </el-tab-pane>
      <el-tab-pane label="全局规则" name="global">
        <div class="pg-list-toolbar">
          <el-tag v-if="globalDirty" type="warning">有未保存更改</el-tag>
          <div class="toolbar global-rule-actions">
            <el-button v-hasPermi="['fortress:rule:edit']" type="primary" icon="Plus" :disabled="globalSaving || globalLoading" @click="openGlobal()">新增全局规则</el-button>
            <el-button v-hasPermi="['fortress:rule:edit']" type="success" :loading="globalSaving" :disabled="!globalDirty || globalLoading" @click="saveGlobal">保存全部</el-button>
            <el-button :loading="globalLoading" :disabled="globalSaving" @click="refreshGlobal">刷新</el-button>
          </div>
        </div>
        <ListTable :data="globalRows" v-loading="globalLoading">
          <el-table-column prop="ruleName" label="名称" min-width="180" />
          <el-table-column label="类型" width="150"><template #default="{ row }">{{ typeLabel(row.ruleType) }}</template></el-table-column>
          <el-table-column prop="priority" label="优先级" width="90" />
          <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
          <el-table-column label="规则配置" min-width="260" show-overflow-tooltip><template #default="{ row }">{{ contentSummary(row.ruleType, row.ruleContent, true) }}</template></el-table-column>
          <el-table-column label="操作" width="160"><template #default="{ row }"><el-button v-hasPermi="['fortress:rule:edit']" link type="primary" :disabled="globalSaving" @click="openGlobal(row)">编辑</el-button><el-button v-hasPermi="['fortress:rule:edit']" link type="danger" :disabled="globalSaving" @click="removeGlobal(row)">移除</el-button></template></el-table-column>
        </ListTable>
        <ListPagination v-model:page="globalPage" v-model:page-size="globalSize" :total="globalTotal" />
      </el-tab-pane>
    </el-tabs>
    </div>

    <el-dialog v-model="groupDialog" :title="groupForm.id ? '编辑规则组' : '新增规则组'" width="min(540px, 94vw)" :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving" destroy-on-close>
      <el-form ref="groupRef" :model="groupForm" :rules="groupRules" :disabled="saving" label-width="90px" @submit.prevent="submitGroup">
        <el-form-item label="名称" prop="groupName"><el-input v-model="groupForm.groupName" maxlength="128" /></el-form-item>
        <el-form-item label="优先级"><el-input-number v-model="groupForm.priority" :min="0" :max="9999" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="groupForm.enabled" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="groupForm.remark" type="textarea" maxlength="500" /></el-form-item>
      </el-form>
      <template #footer><el-button :disabled="saving" @click="groupDialog = false">取消</el-button><el-button type="primary" :loading="saving" @click="submitGroup">保存</el-button></template>
    </el-dialog>

    <RuleEditor v-model="ruleDialog" :rule="editingRule" :global="editingGlobal" :saving="saving" :dictionaries="dictionaryCatalog" :dictionary-loading="dictionaryLoading" :dictionary-error="dictionaryError" @refresh-dictionaries="refreshDictionaries" @submit="submitRule" />
  </div>
</template>

<script setup name="FortressRules">
import { useClientPagination } from '../usePagination'
import DirectorySidebar from '../components/DirectorySidebar.vue'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress'
import { checkPermi } from '@/utils/permission'
import RuleEditor from './RuleEditor.vue'
import { typeLabel as labelForType, contentSummary as summarizeContent } from './ruleContent'
import { supportedRuleTypes } from './ruleCatalog'
import { useRuleDictionaries } from './useRuleDictionaries'

const { catalog: dictionaryCatalog, loading: dictionaryLoading, error: dictionaryError, refresh: refreshDictionaries } = useRuleDictionaries()
const typeLabel = type => labelForType(type, dictionaryCatalog.value.ruleTypes)
const contentSummary = (type, raw, global = false) => summarizeContent(type, raw, global, dictionaryCatalog.value)

const canEdit = computed(() => checkPermi(['fortress:rule:edit']))
const groupKeyword = ref('')
const activeTab = ref('groups'), groups = ref([]), selectedGroup = ref(null), rules = ref([]), globalRules = ref([])
const loading = ref(false), groupsError = ref(false), ruleLoading = ref(false), ruleError = ref(false)
const globalLoading = ref(false), globalSaving = ref(false), saving = ref(false)
const groupDialog = ref(false), ruleDialog = ref(false), groupRef = ref()
const editingRule = ref(null), editingGlobal = ref(false), editingGroupId = ref(''), globalDirty = ref(false)
const emptyGroupForm = () => ({ groupName: '', enabled: true, priority: 0, remark: '' })
const groupForm = ref(emptyGroupForm())
const groupRules = { groupName: [{ required: true, whitespace: true, message: '请输入规则组名称', trigger: 'blur' }] }

let groupsRequest = 0, rulesRequest = 0
async function loadGroups(preferredId) {
  const request = ++groupsRequest
  loading.value = true
  groupsError.value = false
  try {
    const { data } = await api.listRuleGroups()
    if (request !== groupsRequest) return
    groups.value = data || []
    const current = groups.value.find(item => item.id === (preferredId ?? selectedGroup.value?.id)) || groups.value[0]
    void selectGroup(current)
  } catch {
    if (request === groupsRequest) groupsError.value = true
  } finally {
    if (request === groupsRequest) loading.value = false
  }
}
async function selectGroup(group) {
  const request = ++rulesRequest
  selectedGroup.value = group || null
  rules.value = []
  ruleError.value = false
  ruleLoading.value = !!group
  if (!group) return
  try {
    const { data } = await api.listRules(group.id)
    if (request === rulesRequest) rules.value = data || []
  } catch {
    if (request === rulesRequest) ruleError.value = true
  } finally {
    if (request === rulesRequest) ruleLoading.value = false
  }
}
function openGroup(row) {
  if (!canEdit.value || saving.value) return
  groupForm.value = row ? { id: row.id, groupName: row.groupName, enabled: row.enabled, priority: row.priority, remark: row.remark || '' } : emptyGroupForm()
  groupDialog.value = true
}
async function submitGroup() {
  if (!canEdit.value || saving.value || !groupRef.value) return
  saving.value = true
  try {
    if (!await groupRef.value.validate().catch(() => false)) return
    const { id, ...payload } = groupForm.value
    const result = id ? await api.updateRuleGroup(id, payload) : await api.createRuleGroup(payload)
    groupDialog.value = false
    groupKeyword.value = ''
    await loadGroups(id ?? result.data?.id)
    ElMessage.success('规则组已保存')
  } catch {
    // The shared request handler displays the service error.
  } finally { saving.value = false }
}
async function handleGroupAction(action, group) {
  if (!canEdit.value || saving.value) return
  if (action === 'edit') return openGroup(group)
  if (action !== 'delete') return
  const confirmed = await ElMessageBox.confirm(`删除规则组“${group.groupName}”及其规则项？`, '删除规则组', { type: 'warning' }).catch(() => false)
  if (!confirmed) return
  saving.value = true
  try {
    await api.deleteRuleGroup(group.id)
    await loadGroups()
    ElMessage.success('规则组已删除')
  } catch {
    // The shared request handler displays the service error.
  } finally { saving.value = false }
}
async function openRule (row) {
  const group = selectedGroup.value
  if (!group) return
  await refreshDictionaries()
  if (selectedGroup.value?.id !== group.id) return
  editingRule.value = row || null; editingGlobal.value = false
  editingGroupId.value = group.id
  ruleDialog.value = true
}
async function openGlobal (row) {
  if (globalSaving.value || globalLoading.value) return
  if (!row && globalRules.value.length >= 200) return ElMessage.warning('全局规则最多 200 条')
  await refreshDictionaries()
  editingRule.value = row || null; editingGlobal.value = true
  ruleDialog.value = true
}
async function submitRule (payload) {
  if (editingGlobal.value) {
    if (editingRule.value) {
      const index = globalRules.value.indexOf(editingRule.value)
      if (index < 0) return ElMessage.warning('规则已刷新，请重新打开编辑')
      globalRules.value.splice(index, 1, { ...editingRule.value, ...payload })
    } else globalRules.value.push(payload)
    globalDirty.value = true; ruleDialog.value = false
    ElMessage.success('已加入待保存列表，点击“保存全部”后生效')
    return
  }
  saving.value = true
  try {
    if (editingRule.value?.id) await api.updateRule(editingGroupId.value, editingRule.value.id, payload)
    else await api.createRule(editingGroupId.value, payload)
    ruleDialog.value = false; await loadGroups(); ElMessage.success('规则已保存')
  } finally { saving.value = false }
}
async function removeRule(row) {
  const groupId = selectedGroup.value?.id
  if (!groupId || !canEdit.value || saving.value) return
  const confirmed = await ElMessageBox.confirm(`删除规则“${row.ruleName}”？`, '删除规则', { type: 'warning' }).catch(() => false)
  if (!confirmed) return
  await api.deleteRule(groupId, row.id)
  await loadGroups()
}
function removeGlobal (row) { const index = globalRules.value.indexOf(row); if (index >= 0) { globalRules.value.splice(index, 1); globalDirty.value = true } }
async function loadGlobal () { globalLoading.value = true; try { globalRules.value = (await api.listGlobalRules()).data || []; globalDirty.value = false } finally { globalLoading.value = false } }
async function refreshGlobal () {
  if (globalDirty.value) { try { await ElMessageBox.confirm('刷新将丢弃尚未保存的全局规则更改，是否继续？', '刷新全局规则', { type: 'warning' }) } catch { return } }
  await loadGlobal()
}
async function saveGlobal () {
  globalSaving.value = true
  try {
    await api.saveGlobalRules(globalRules.value.map(({ ruleName, ruleType, ruleContent, enabled, priority }) => ({ ruleName, ruleType, ruleContent, enabled, priority })))
    globalDirty.value = false; ElMessage.success('全局规则已保存'); await loadGlobal()
  } finally { globalSaving.value = false }
}
onMounted(() => { loadGroups(); loadGlobal() })
onBeforeUnmount(() => { groupsRequest++; rulesRequest++ })
const { page: rulePage, pageSize: ruleSize, total: ruleTotal, pageRows: ruleRows } = useClientPagination(computed(() => rules.value), [() => selectedGroup.value?.id])
const { page: globalPage, pageSize: globalSize, total: globalTotal, pageRows: globalRows } = useClientPagination(globalRules)
</script>

<style scoped>
.pg-rule-detail { min-width: 0; }
.pg-rule-detail-heading { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 10px; border-bottom: 1px solid var(--pg-border); padding-bottom: 10px; margin-bottom: 10px; }
.pg-rule-detail-heading h2 { display: flex; gap: 8px; align-items: center; margin: 0 0 6px; font-size: 14px; font-weight: 600; overflow-wrap: anywhere; }
.pg-rule-detail-heading h2 .el-tag { flex-shrink: 0; }
.pg-rule-detail-heading p { font-size: 12px; color: var(--pg-muted); margin: 0; }
.global-rule-actions { justify-content: flex-end; gap: 8px; margin-inline-start: auto; }
</style>
