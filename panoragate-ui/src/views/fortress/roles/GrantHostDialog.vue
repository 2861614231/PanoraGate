<template>
  <el-dialog v-model="visible" :title="`主机授权 · ${host.assetName}`" width="min(640px, 96vw)" append-to-body
    :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving">
    <div v-loading="detailLoading" class="host-grant-body">
      <el-alert v-if="detailError" type="error" title="主机详情加载失败" :closable="false" show-icon>
        <el-button link type="primary" @click="loadDetail">重试</el-button>
      </el-alert>
      <el-empty v-else-if="!detailLoading && (!protocols.length || !ips.length)" description="此主机没有可授权的协议或 IP" :image-size="64" />
      <el-tabs v-else-if="protocols.length && ips.length" v-model="activeProtocol" aria-label="主机协议">
        <el-tab-pane v-for="protocol in protocols" :key="protocol" :label="protocol.toUpperCase()" :name="protocol" />
      </el-tabs>

      <template v-if="endpointId">
        <div v-if="protocolEndpoints.length > 1" class="target-field">
          <span>连接端口</span>
          <el-select v-model="endpointId" :disabled="saving" aria-label="连接端口">
            <el-option v-for="endpoint in protocolEndpoints" :key="endpoint.id" :value="endpoint.id"
              :label="`${endpoint.componentName} · ${endpoint.overridePort ?? endpoint.sourcePort}`" />
          </el-select>
        </div>
        <p class="scope-note">本入口的新增授权适用于本主机的所有启用 IP，包括子 IP。</p>
        <el-checkbox v-model="manualLogin" :disabled="saving">允许手动输入账号密码</el-checkbox>
        <p class="scope-note manual-note">不必选择托管账号。勾选后，成员可以在网页连接时自行输入凭据。</p>

        <div class="account-heading">
          <h3>托管账号</h3>
          <el-input v-if="accounts.length > 8" v-model="accountKeyword" clearable prefix-icon="Search" placeholder="搜索账号" aria-label="搜索托管账号" />
        </div>
        <div v-loading="accountsLoading" class="account-list">
          <el-alert v-if="accountsError" title="托管账号加载失败" type="error" :closable="false">
            <el-button link type="primary" @click="loadAccounts">重试</el-button>
          </el-alert>
          <el-checkbox-group v-else-if="visibleAccounts.length" v-model="selectedIds" :disabled="saving" aria-label="托管账号">
            <div v-for="account in visibleAccounts" :key="account.id" class="account-option">
              <el-checkbox :value="account.id">{{ account.account }}</el-checkbox>
              <el-tag v-if="grantedIds.has(account.id) && !selectedIds.includes(account.id)" type="danger" size="small" effect="plain">待撤销</el-tag>
              <el-tag v-else-if="legacyIds.has(account.id)" type="warning" size="small" effect="plain">原按 IP 授权</el-tag>
              <el-tag v-else-if="grantedIds.has(account.id)" type="info" size="small" effect="plain">已授权</el-tag>
            </div>
          </el-checkbox-group>
          <p v-else-if="!accountsLoading" class="account-empty">{{ accounts.length ? '没有匹配的托管账号' : '此协议暂无托管账号' }}</p>
        </div>
      </template>
    </div>
    <template #footer>
      <div class="grant-footer">
        <span v-if="endpointId">{{ tooManyChanges ? '每次最多新增和撤销各 100 个账号' : `新增 ${addedIds.length} 个，撤销 ${removedIds.length} 个托管账号` }}</span>
        <div class="grant-buttons">
          <el-button :disabled="saving" @click="visible = false">关闭</el-button>
          <el-button type="primary" :loading="saving" :disabled="!canSave" @click="save">保存当前入口授权</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup>
import { ElMessage } from 'element-plus'
import * as api from '@/api/fortress'

const props = defineProps({
  host: { type: Object, required: true },
  roleId: { type: [Number, String], required: true },
  grants: { type: Array, required: true },
  preferredProtocol: String
})
const visible = defineModel({ type: Boolean, required: true })
const emit = defineEmits(['saved'])
const detail = ref(null), accounts = ref([])
const detailLoading = ref(false), accountsLoading = ref(false), saving = ref(false)
const detailError = ref(false), accountsError = ref(false)
const activeProtocol = ref(''), endpointId = ref(''), accountKeyword = ref('')
const accountDrafts = reactive(new Map()), manualDrafts = reactive(new Map()), saved = reactive(new Map())

function isActive(item) {
  return item?.enabled && (!item.sourceStatus || item.sourceStatus === 'ACTIVE')
}

const ips = computed(() => (detail.value?.ips || []).filter(isActive))
const endpoints = computed(() => ips.value.length ? (detail.value?.endpoints || []).filter(isActive) : [])
const protocols = computed(() => [...new Set(endpoints.value.map(endpoint => endpoint.protocol))])
const protocolEndpoints = computed(() => endpoints.value.filter(endpoint => endpoint.protocol === activeProtocol.value))
const endpointGrants = computed(() => saved.get(endpointId.value) ?? props.grants.filter(row => row.endpointId === endpointId.value))
const grantedIds = computed(() => new Set(endpointGrants.value.map(row => row.accountId).filter(Boolean)))
const selectedIds = computed({
  get: () => accountDrafts.get(endpointId.value) ?? [...grantedIds.value],
  set: ids => accountDrafts.set(endpointId.value, ids)
})
const manualGranted = computed(() => endpointGrants.value.some(row => row.accountId == null))
const manualLogin = computed({
  get: () => manualDrafts.get(endpointId.value) ?? manualGranted.value,
  set: enabled => manualDrafts.set(endpointId.value, enabled)
})
const legacyIds = computed(() => new Set(endpointGrants.value.filter(row => row.assetIpId).map(row => row.accountId)))
const visibleAccounts = computed(() => {
  const term = accountKeyword.value.trim().toLowerCase()
  return accounts.value.filter(account => account.account.toLowerCase().includes(term))
})
const addedIds = computed(() => {
  const available = new Set(accounts.value.map(account => account.id))
  return selectedIds.value.filter(id => available.has(id) && !grantedIds.value.has(id))
})
const removedIds = computed(() => {
  const selected = new Set(selectedIds.value)
  return [...grantedIds.value].filter(id => !selected.has(id))
})
const manualChanged = computed(() => manualLogin.value !== manualGranted.value)
const tooManyChanges = computed(() => addedIds.value.length > 100 || removedIds.value.length > 100)
const canSave = computed(() => !detailLoading.value && !saving.value && !!endpointId.value && !tooManyChanges.value &&
  (!accountDrafts.has(endpointId.value) || (!accountsLoading.value && !accountsError.value)) &&
  (manualChanged.value || addedIds.value.length > 0 || removedIds.value.length > 0))

async function loadDetail() {
  detailLoading.value = true
  detailError.value = false
  try {
    const { data } = await api.getAsset(props.host.id)
    detail.value = isActive(data) ? data : null
    activeProtocol.value = protocols.value.includes(props.preferredProtocol) ? props.preferredProtocol : protocols.value[0] || ''
  } catch {
    detailError.value = true
  } finally {
    detailLoading.value = false
  }
}

let accountsRequest = 0
async function loadAccounts() {
  const request = ++accountsRequest
  accounts.value = []
  accountsError.value = false
  accountsLoading.value = Boolean(endpointId.value)
  if (!endpointId.value) return
  try {
    const { data } = await api.listAccounts(endpointId.value)
    if (request === accountsRequest) accounts.value = data || []
  } catch {
    if (request === accountsRequest) accountsError.value = true
  } finally {
    if (request === accountsRequest) accountsLoading.value = false
  }
}

async function save() {
  if (!canSave.value) return
  saving.value = true
  const endpoint = endpointId.value
  try {
    const { data } = await api.updateGrants(props.roleId, endpoint, {
      manualLogin: manualChanged.value ? manualLogin.value : null,
      addAccountIds: addedIds.value,
      removeAccountIds: removedIds.value
    })
    saved.set(endpoint, data || [])
    accountDrafts.delete(endpoint)
    manualDrafts.delete(endpoint)
    ElMessage.success('授权已更新')
    emit('saved')
  } catch {
    // The shared request handler displays the service error.
  } finally {
    saving.value = false
  }
}

watch(activeProtocol, () => {
  endpointId.value = protocolEndpoints.value[0]?.id || ''
})
watch(endpointId, () => {
  accountKeyword.value = ''
  loadAccounts()
})
onMounted(loadDetail)
onBeforeUnmount(() => { accountsRequest++ })
</script>

<style scoped>
.host-grant-body { min-height: 185px; }
.target-field, .account-heading, .account-option, .grant-footer, .grant-buttons { display: flex; align-items: center; gap: 8px; }
.target-field .el-select { width: 160px; }
.target-field > span, .grant-footer > span { color: var(--pg-muted); }
.scope-note { margin: 10px 0; color: var(--pg-muted); font-size: 12px; }
.manual-note { margin-top: 0; }
.account-heading { justify-content: space-between; margin: 16px 0 8px; }
.account-heading h3 { margin: 0; font-size: 13px; }
.account-heading .el-input { width: 180px; }
.account-list { min-height: 90px; max-height: min(260px, 40vh); overflow: auto; border: 1px solid var(--pg-border); border-radius: 6px; }
.account-option { padding: 4px 12px; justify-content: space-between; }
.account-option + .account-option { border-top: 1px solid var(--pg-border); }
.account-empty { padding: 20px 10px; margin: 0; text-align: center; color: var(--pg-muted); }
.grant-footer { justify-content: space-between; flex-wrap: wrap; }
.grant-buttons { margin-left: auto; }
.grant-buttons .el-button + .el-button { margin-left: 0; }
</style>
