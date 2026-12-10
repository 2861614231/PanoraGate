<template>
  <div :class="{ 'app-container pg-page': !embedded }">
    <div :class="{ 'pg-page-body pg-host-layout accounts-layout': !embedded }">
      <AccountAssetPicker v-if="!embedded" :selected-id="assetId" :system-types="systemTypes" @select="assetId = $event.id" />
      <section class="accounts-panel" aria-label="托管账号列表" v-loading="tableLoading">
        <el-empty v-if="!currentAssetId" description="请从资产列表选择资产" :image-size="76" />
        <el-alert v-else-if="loadFailed" title="资产或托管账号加载失败" type="error" :closable="false" show-icon>
          <el-button link type="primary" @click="loadAccounts">重试</el-button>
        </el-alert>
        <template v-else-if="currentAsset">
          <header class="accounts-toolbar">
            <el-tabs v-if="endpoints.length" v-model="activeProtocol" aria-label="按协议筛选账号" class="accounts-tabs">
              <el-tab-pane v-if="!embedded" :label="`全部账号 (${rows.length})`" name="all" />
              <el-tab-pane v-for="protocol in protocols" :key="protocol"
                :label="embedded ? protocol.toUpperCase() : `${protocol.toUpperCase()} (${protocolCounts.get(protocol) || 0})`" :name="protocol" />
            </el-tabs>
            <div class="accounts-actions">
              <span v-if="!embedded" class="accounts-current-asset" :title="`当前资产：${currentAsset.assetName}`">{{ currentAsset.assetName }}</span>
              <el-button icon="Refresh" :loading="tableLoading" @click="loadAccounts">刷新</el-button>
              <el-button v-if="canEdit" icon="Plus" type="primary" :disabled="tableLoading || !creationEndpoints.length" @click="edit()">新增账号</el-button>
            </div>
          </header>
          <el-empty v-if="!endpoints.length" description="请先在主机信息中添加协议入口" :image-size="70" />
          <template v-else>
            <div v-if="!embedded" class="accounts-filters">
              <el-input v-model="accountKeyword" clearable prefix-icon="Search" maxlength="128" placeholder="搜索当前资产的账号" aria-label="搜索当前资产的账号" />
              <el-radio-group v-model="viewMode" aria-label="账号显示方式">
                <el-radio-button value="list" title="列表视图"><el-icon aria-hidden="true"><List /></el-icon><span class="sr-only">列表视图</span></el-radio-button>
                <el-radio-button value="cards" title="卡片视图"><el-icon aria-hidden="true"><Grid /></el-icon><span class="sr-only">卡片视图</span></el-radio-button>
              </el-radio-group>
            </div>
            <ListTable v-if="embedded || viewMode === 'list'" :data="mainRows" row-key="id" :empty-text="emptyAccounts">
              <el-table-column prop="account" label="账号" min-width="108" show-overflow-tooltip>
                <template #default="{ row }"><div class="account-name"><el-icon aria-hidden="true"><User /></el-icon><span>{{ row.account }}</span></div></template>
              </el-table-column>
              <el-table-column v-if="!embedded || endpoints.length > 1" label="协议与入口" min-width="185">
                <template #default="{ row }"><div class="account-entry"><ProtocolBadge :protocol="row.protocol" /><span :title="endpointLabels.get(row.fortressEndpointId)">{{ endpointLabels.get(row.fortressEndpointId) || '—' }}</span></div></template>
              </el-table-column>
              <el-table-column label="密码方式" width="106"><template #default="{ row }"><el-tag :type="row.passwordConfigured ? 'success' : 'info'" size="small">{{ row.passwordConfigured ? '托管密码' : '连接时输入' }}</el-tag></template></el-table-column>
              <el-table-column label="连接参数" width="96"><template #default="{ row }">{{ row.paramConfigured ? '已配置' : '无额外参数' }}</template></el-table-column>
              <el-table-column v-if="!embedded" label="入口状态" width="90">
                <template #default="{ row }"><span class="account-entry-status" :data-state="entryState(row).state">{{ entryState(row).label }}</span></template>
              </el-table-column>
              <el-table-column v-if="canEdit" label="操作" width="110" fixed="right">
                <template #default="{ row }"><AccountRowActions :account="row.account" @edit="edit(row)" @remove="remove(row)" /></template>
              </el-table-column>
            </ListTable>
            <ListViewport v-else>
              <div v-if="mainRows.length" class="account-cards">
                <article v-for="row in mainRows" :key="row.id" class="account-card">
                  <header class="account-card-heading">
                    <div class="account-name"><span class="pg-identity-icon"><el-icon aria-hidden="true"><User /></el-icon></span><h3 :title="row.account">{{ row.account }}</h3></div>
                    <ProtocolBadge :protocol="row.protocol" />
                  </header>
                  <p class="account-card-entry" :title="endpointLabels.get(row.fortressEndpointId)">{{ endpointLabels.get(row.fortressEndpointId) || '—' }}</p>
                  <dl class="account-card-details">
                    <div><dt>密码方式</dt><dd><el-tag :type="row.passwordConfigured ? 'success' : 'info'" size="small">{{ row.passwordConfigured ? '托管密码' : '连接时输入' }}</el-tag></dd></div>
                    <div><dt>连接参数</dt><dd>{{ row.paramConfigured ? '已配置' : '无额外参数' }}</dd></div>
                    <div><dt>入口状态</dt><dd><span class="account-entry-status" :data-state="entryState(row).state">{{ entryState(row).label }}</span></dd></div>
                  </dl>
                  <AccountRowActions v-if="canEdit" class="account-card-actions" :account="row.account" @edit="edit(row)" @remove="remove(row)" />
                </article>
              </div>
              <el-empty v-else :description="emptyAccounts" :image-size="70" />
            </ListViewport>
            <ListPagination v-model:page="mainPage" v-model:page-size="mainSize" :total="mainTotal" />
          </template>
        </template>
      </section>
    </div>
    <el-dialog v-model="dialog" :title="form.id ? '编辑托管账号' : '新增托管账号'" width="min(600px, 94vw)" :append-to-body="embedded"
      :show-close="!saving" :close-on-click-modal="!saving" :close-on-press-escape="!saving" destroy-on-close @closed="closeEditor">
      <el-form ref="formRef" :model="form" label-width="110px" :rules="rules" :disabled="saving" autocomplete="off" @submit.prevent="submit">
        <el-form-item label="所属资产"><strong>{{ currentAsset?.assetName }}</strong></el-form-item>
        <el-form-item label="所属入口">
          <el-select v-if="!form.id && creationEndpoints.length > 1" :model-value="form.endpointId" style="width:100%" @change="changeEditorEndpoint">
            <el-option v-for="entry in creationEndpoints" :key="entry.id" :value="entry.id" :label="`${entry.protocol.toUpperCase()} · ${endpointLabel(entry)}`" />
          </el-select>
          <div v-else-if="editorEndpoint" class="account-entry"><ProtocolBadge :protocol="editorEndpoint.protocol" /><span>{{ endpointLabel(editorEndpoint) }}</span></div>
        </el-form-item>
        <el-form-item label="账号" prop="account"><el-input v-model="form.account" maxlength="128" autocomplete="off" /></el-form-item>
        <el-form-item :label="editorEndpoint?.protocol === 'vnc' ? (form.id ? '新 VNC 密码' : 'VNC 密码') : (form.id ? '新密码' : '密码')">
          <el-input v-model="form.password" type="password" show-password autocomplete="new-password" maxlength="8192" :placeholder="form.id ? '留空保留原密码' : '留空则在连接时输入密码'" />
          <span v-if="editorEndpoint?.protocol === 'vnc'" class="account-field-note">传统 VNC 认证使用目标 VNC 服务设置的密码，不等同于 Linux 系统账号密码。</span>
        </el-form-item>
        <el-alert v-if="schemaFailed" title="连接参数加载失败" type="error" :closable="false"><el-button link type="primary" @click="loadSchema">重试</el-button></el-alert>
        <p v-else-if="schemaLoading" class="pg-secondary" role="status">正在读取连接参数…</p>
        <template v-else-if="editableFields.length">
          <el-form-item v-if="form.id" label="连接参数"><el-checkbox v-model="replaceParams">整体替换连接参数</el-checkbox></el-form-item>
          <template v-if="!form.id || replaceParams">
            <el-alert v-if="form.id" title="填写完整的新参数后保存，将整体替换原连接参数。" type="warning" :closable="false" />
            <el-form-item v-for="field in visibleFields" :key="field.key" :label="field.label" :required="field.required">
              <el-select v-if="field.type === 'SELECT'" v-model="params[field.key]"><el-option v-for="option in field.options" :key="option.value" :value="option.value" :label="option.label" /></el-select>
              <el-input-number v-else-if="field.type === 'NUMBER'" v-model="params[field.key]" :min="0" :precision="0" />
              <el-switch v-else-if="field.type === 'SWITCH'" v-model="params[field.key]" />
              <el-input v-else v-model="params[field.key]" :type="field.secret ? 'password' : 'text'" :placeholder="field.placeholder" maxlength="2048" autocomplete="off" />
            </el-form-item>
          </template>
        </template>
      </el-form>
      <template #footer><el-button :disabled="saving" @click="dialog = false">取消</el-button><el-button type="primary" :loading="saving" :disabled="schemaLoading || schemaFailed" @click="submit">保存</el-button></template>
    </el-dialog>
  </div>
</template>
<script setup name="FortressAccounts">
import { useClientPagination } from '../usePagination'
import AccountAssetPicker from './AccountAssetPicker.vue'
import AccountRowActions from './AccountRowActions.vue'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import ListViewport from '../components/ListViewport.vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress'
import { checkPermi } from '@/utils/permission'
import { getDicts } from '@/api/system/dict/data'
import { systemTypeDictionary, systemTypeOptions } from '../assets/systemTypes.js'
import { accountRowsForFilter, accountEndpointLabel, accountEntryState, endpointsForAccountCreation } from './accountDirectory.js'
import { editableAccountParamFields, initialAccountParams } from './accountParameters.js'
const props = defineProps({ host: Object })
const embedded = computed(() => !!props.host)
const canEdit = computed(() => checkPermi(['fortress:account:edit']))
const assetId = ref(''), detail = ref(null), activeProtocol = ref('all'), accountKeyword = ref(''), viewMode = ref('list')
const systemTypes = ref([])
const currentAssetId = computed(() => props.host?.id || assetId.value)
const currentAsset = computed(() => props.host || detail.value)
const endpoints = computed(() => currentAsset.value?.endpoints || [])
const endpointById = computed(() => new Map(endpoints.value.map(item => [item.id, item])))
const protocols = computed(() => [...new Set(endpoints.value.map(item => item.protocol))])
const entryState = row => accountEntryState(currentAsset.value, endpointById.value.get(row.fortressEndpointId))
const creationEndpoints = computed(() => endpointsForAccountCreation(
  embedded.value ? endpoints.value.filter(entry => entry.protocol === activeProtocol.value) : endpoints.value, activeProtocol.value))
const endpointLabel = accountEndpointLabel
const endpointLabels = computed(() => new Map(endpoints.value.map(item => [item.id, endpointLabel(item)])))
watch(protocols, values => {
  if (!values.includes(activeProtocol.value)) activeProtocol.value = embedded.value ? values[0] || '' : 'all'
}, { immediate: true })
const rows = ref([]), tableLoading = ref(false), loadFailed = ref(false)
const protocolCounts = computed(() => {
  const counts = new Map()
  for (const row of rows.value) counts.set(row.protocol, (counts.get(row.protocol) || 0) + 1)
  return counts
})
const emptyAccounts = computed(() => accountKeyword.value.trim() ? '没有匹配的账号' : '暂无托管账号')
const dialog = ref(false), saving = ref(false), form = ref({}), formRef = ref(), schema = ref({ fields: [] }), params = ref({}), replaceParams = ref(false)
const schemaLoading = ref(false), schemaFailed = ref(false)
const editorEndpoint = computed(() => endpoints.value.find(item => item.id === form.value.endpointId))
const filteredRows = computed(() => accountRowsForFilter(rows.value, activeProtocol.value, accountKeyword.value))
const rules = { account: [{ required: true, whitespace: true, message: '请输入账号', trigger: 'blur' }] }
// 暂不开放「目标 TLS」输入。恢复时仅在为 Windows 资产新增托管账号时展示。
const targetTlsInputEnabled = false
const editableFields = computed(() => editableAccountParamFields(schema.value.fields ?? [], {
  targetTlsInputEnabled, editing: !!form.value.id, systemType: currentAsset.value?.systemType
}))
const visibleFields = computed(() => editableFields.value.filter(field => {
  if (!field.visibleWhen) return true
  const [key, value] = field.visibleWhen.split('='); return String(params.value[key] ?? '') === value
}))
let generation = 0
let editGeneration = 0
async function loadAccounts() {
  const current = ++generation
  const id = currentAssetId.value
  loadFailed.value = false
  tableLoading.value = !!id
  if (!id) return
  try {
    const [assetResponse, accountResponse] = await Promise.all([
      embedded.value ? Promise.resolve(null) : api.getAsset(id), api.listAssetAccounts(id)
    ])
    if (current !== generation) return
    if (assetResponse) detail.value = assetResponse.data
    rows.value = accountResponse.data || []
  } catch {
    if (current === generation) { loadFailed.value = true; rows.value = [] }
  } finally {
    if (current === generation) tableLoading.value = false
  }
}
watch(currentAssetId, () => {
  detail.value = null
  rows.value = []
  activeProtocol.value = embedded.value ? protocols.value[0] || '' : 'all'
  accountKeyword.value = ''
  dialog.value = false
  closeEditor()
  void loadAccounts()
}, { immediate: true })
function edit(row) {
  if (!canEdit.value || tableLoading.value) return
  const target = row
    ? endpoints.value.find(item => item.id === row.fortressEndpointId)
    : creationEndpoints.value[0]
  if (!target) return
  replaceParams.value = false
  form.value = { id: row?.id, endpointId: target.id, account: row?.account || '', password: '' }
  dialog.value = true
  void loadSchema()
}
function changeEditorEndpoint(endpointId) {
  if (form.value.id || !creationEndpoints.value.some(entry => entry.id === endpointId)) return
  form.value.endpointId = endpointId
  form.value.password = ''
  void loadSchema()
}
async function loadSchema() {
  if (!editorEndpoint.value) return
  const current = ++editGeneration
  schemaLoading.value = true
  schemaFailed.value = false
  schema.value = { fields: [] }
  params.value = {}
  try {
    const { data } = await api.accountSchema(editorEndpoint.value.protocol)
    if (current !== editGeneration) return
    schema.value = data
    params.value = initialAccountParams(schema.value.fields ?? [], !!form.value.id)
  } catch {
    if (current === editGeneration) schemaFailed.value = true
  } finally {
    if (current === editGeneration) schemaLoading.value = false
  }
}
function closeEditor() {
  ++editGeneration
  form.value = {}; params.value = {}; schemaLoading.value = false; schemaFailed.value = false
}
async function submit() {
  const current = editGeneration, id = currentAssetId.value
  if (saving.value || schemaLoading.value || schemaFailed.value || !editorEndpoint.value || !formRef.value) return
  if (!await formRef.value.validate().catch(() => false) || current !== editGeneration || saving.value) return
  const replace = !form.value.id || replaceParams.value
  if (replace && visibleFields.value.some(f => f.required && !String(params.value[f.key] ?? '').trim())) { ElMessage.warning('请填写完整的必填连接参数'); return }
  saving.value = true
  try {
    await api.saveAccount(form.value.id, { ...form.value, paramJson: replace ? JSON.stringify(params.value) : null })
    if (current === editGeneration) dialog.value = false
    ElMessage.success('托管账号已保存')
    if (id === currentAssetId.value) await loadAccounts()
  } finally { saving.value = false }
}
async function remove(row) {
  if (!canEdit.value || tableLoading.value) return
  const id = currentAssetId.value
  const entry = endpointLabels.value.get(row.fortressEndpointId)
  const targetLabel = entry ? `${currentAsset.value.assetName} · ${entry}` : currentAsset.value.assetName
  const confirmed = await ElMessageBox.confirm(`删除「${targetLabel}」的账号「${row.account}」会同时删除关联的资源授权。是否继续？`, '删除托管账号', { type: 'warning' }).catch(() => false)
  if (!confirmed || id !== currentAssetId.value) return
  await api.deleteAccount(row.id, row.fortressEndpointId)
  ElMessage.success('托管账号已删除')
  if (id === currentAssetId.value) await loadAccounts()
}
onMounted(async () => {
  if (embedded.value) return
  try { systemTypes.value = systemTypeOptions((await getDicts(systemTypeDictionary)).data) }
  catch { /* Fall back to the system type code already returned with each asset. */ }
})
onBeforeUnmount(() => {
  generation++
  closeEditor()
})
const { page: mainPage, pageSize: mainSize, total: mainTotal, pageRows: mainRows } = useClientPagination(filteredRows, [currentAssetId, activeProtocol, accountKeyword])
</script>
<style scoped>
.accounts-panel { min-width: 0; min-height: 140px; }
/* The result pane sets the row height; long asset lists scroll without stretching it. */
.accounts-layout > .account-asset-picker { contain: size; }
.accounts-layout > .accounts-panel { min-height: 440px; }
.accounts-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 12px; margin-bottom: 10px; border-bottom: 1px solid var(--pg-border); }
.accounts-tabs { flex: 1 1 136px; min-width: 0; }
.accounts-tabs :deep(.el-tabs__header) { margin: 0; }
.accounts-tabs :deep(.el-tabs__nav-wrap::after) { display: none; }
.accounts-actions, .accounts-filters, .account-entry, .account-name { display: flex; align-items: center; gap: 8px; }
.accounts-actions { margin-left: auto; max-width: 100%; padding-block: 3px; }
.accounts-actions .el-button { margin: 0; flex: none; }
.accounts-current-asset { min-width: 0; max-width: min(160px, 18vw); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--pg-muted); font-size: 12px; }
.account-card-details { margin: 0; font-size: 12px; }
.account-card-details div { display: flex; align-items: baseline; gap: 6px; min-width: 0; }
.account-card-details dt { color: var(--pg-muted); flex: none; }
.account-card-details dd { margin: 0; color: var(--pg-text); min-width: 0; overflow-wrap: anywhere; }
.accounts-tabs :deep(.el-tabs__item) { padding-inline: 14px; }
.accounts-filters { justify-content: space-between; flex-wrap: wrap; margin-bottom: 10px; }
.accounts-filters .el-input { width: min(100%, 280px); }
.accounts-filters :deep(.el-radio-button__inner) { display: grid; place-items: center; min-width: 30px; }
.account-entry > span:last-child, .account-card-entry, .account-name span, .account-card-heading h3 { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.account-entry > span:last-child, .account-card-entry { color: var(--pg-muted); }
.account-name { min-width: 0; color: var(--pg-text); }
.account-name .el-icon { flex: none; }
.account-entry-status { display: inline-flex; align-items: center; gap: 6px; white-space: nowrap; }
.account-entry-status::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: var(--pg-muted); }
.account-entry-status[data-state='enabled']::before { background: var(--el-color-success); }
.account-entry-status[data-state='disabled']::before { background: var(--el-color-danger); }
.account-cards { display: grid; grid-template-columns: repeat(auto-fill, minmax(min(100%, 240px), 1fr)); align-content: start; gap: 10px; }
.account-card { min-width: 0; padding: 12px; border: 1px solid var(--pg-border); border-radius: 8px; }
.account-card-heading { display: flex; align-items: center; justify-content: space-between; gap: 6px; }
.account-card-heading h3 { margin: 0; font-size: 14px; font-weight: 600; }
.account-card-entry { margin: 8px 0; font-size: 12px; }
.account-card-details { display: grid; gap: 5px; }
.account-card-details div { justify-content: space-between; }
.account-card-actions { justify-content: flex-end; margin-top: 9px; padding-top: 6px; border-top: 1px solid var(--pg-border); }
.account-field-note { margin-top: 6px; color: var(--pg-muted); font-size: 12px; line-height: 1.6; }
.el-alert { margin-bottom: 14px; }
.sr-only { position: absolute; width: 1px; height: 1px; padding: 0; margin: -1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
@media (max-width: 800px) {
  .accounts-layout > .account-asset-picker { contain: none; }
  .accounts-layout > .accounts-panel { min-height: 140px; }
}
</style>
