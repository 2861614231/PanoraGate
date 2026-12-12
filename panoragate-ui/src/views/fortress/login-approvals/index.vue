<template>
  <div class="app-container pg-page">
    <div class="pg-page-body">
      <el-tabs :model-value="query.scope" @tab-change="changeScope">
        <el-tab-pane v-if="mayReview" label="我的待办" name="pending" />
        <el-tab-pane v-if="mayApply" label="我发起的" name="mine" />
        <el-tab-pane v-if="maySeeLog" label="审批日志" name="log" />
      </el-tabs>
      <el-tag v-if="query.scope === 'mine' && historyTarget" class="pg-history-target" type="info" closable @close="clearHistoryTarget">资产：{{ historyLabel }}</el-tag>
      <div class="pg-list-toolbar">
        <div class="pg-list-filters">
          <el-input v-model="query.keyword" clearable prefix-icon="Search" placeholder="搜索资产、IP、账号或原因" maxlength="100" @keyup.enter="reset" />
          <el-radio-group v-if="query.scope !== 'pending'" v-model="query.status" aria-label="审批状态">
            <el-radio-button value="">全部</el-radio-button>
            <el-radio-button v-for="(label, value) in statuses" :key="value" :value="value">{{ label }}</el-radio-button>
          </el-radio-group>
          <ProtocolFilter v-model="query.protocol" :purpose="query.scope === 'mine' ? undefined : 'approve'" />
        </div>
        <el-button class="login-approval-refresh" icon="Refresh" :loading="loading" @click="load">刷新</el-button>
      </div>
      <ListTable :data="rows" v-loading="loading" :row-key="row => row.source + ':' + row.id">
        <el-table-column prop="userId" label="申请人 ID" width="105" />
        <el-table-column prop="assetName" label="资产" min-width="150" show-overflow-tooltip />
        <el-table-column prop="hostAddress" label="IP" min-width="150" />
        <el-table-column label="协议" width="145"><template #default="{ row }"><ProtocolBadge :protocol="row.protocol" /></template></el-table-column>
        <el-table-column prop="accountName" label="账号" min-width="110" />
        <el-table-column prop="reason" label="运维原因" min-width="180" show-overflow-tooltip />
        <el-table-column label="状态" width="100"><template #default="{ row }"><el-tag :type="statusType(row.effectiveStatus)">{{ statuses[row.effectiveStatus] || row.effectiveStatus }}</el-tag></template></el-table-column>
        <el-table-column prop="requestedAt" label="申请时间" min-width="175" :formatter="formatTime" />
        <el-table-column label="审批期限" min-width="175"><template #default="{ row }">{{ approvalTime(row.expiresAt) }}</template></el-table-column>
        <el-table-column label="使用时间段" min-width="210"><template #default="{ row }">{{ authorizationPeriod(row) }}</template></el-table-column>
        <el-table-column label="使用方式" min-width="125"><template #default="{ row }">{{ row.usageMode === 'window' ? '时间段审批' : '单次审批' }} · {{ row.usedCount }} 次</template></el-table-column>
        <el-table-column v-if="query.scope !== 'pending'" prop="decisionReason" label="拒绝原因" min-width="150" show-overflow-tooltip />
        <el-table-column v-if="query.scope === 'log'" prop="reviewerId" label="处理人 ID" width="105" />
        <el-table-column label="操作" width="140" fixed="right"><template #default="{ row }">
          <template v-if="canDecide(row)"><el-button link type="primary" :loading="deciding === row.source + row.id" @click="decide(row, true)">批准</el-button><el-button link type="danger" :disabled="!!deciding" @click="decide(row, false)">拒绝</el-button></template>
          <el-button v-else-if="query.scope === 'mine' && row.effectiveStatus === 'PENDING'" link type="danger" @click="withdraw(row)">撤销</el-button>
          <span v-else class="pg-secondary">—</span>
        </template></el-table-column>
      </ListTable>
      <ListPagination v-model:page="page" v-model:page-size="pageSize" :total="total" />
    </div>
  </div>
</template>
<script setup name="FortressLoginApprovals">
import { ElMessageBox, ElMessage } from 'element-plus'
import { loginApprovals } from '@/api/fortress/lists'
import * as ssh from '@/api/fortress/ssh'
import * as database from '@/api/fortress/database'
import * as desktop from '@/api/fortress/desktop'
import useUserStore from '@/store/modules/user'
import { useRemoteList } from '../usePagination'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import ProtocolFilter from '../components/ProtocolFilter.vue'
import { checkPermi } from '@/utils/permission'
import { approvalTime, authorizationPeriod, loginApprovalStates as statuses } from './approvalState.js'
import { approvalHistoryParams, approvalHistoryTarget } from './approvalHistory.js'
const route = useRoute(), router = useRouter(), user = useUserStore(), deciding = ref('')
const mayReview = checkPermi(['fortress:ssh:approve', 'fortress:database:approve', 'fortress:desktop:approve'])
const mayApply = checkPermi(['fortress:target:list']), maySeeLog = String(user.id) === '1'
const historyTarget = computed(() => approvalHistoryTarget(route.query))
const historyLabel = computed(() => typeof route.query.assetLabel === 'string' && route.query.assetLabel.trim() ? route.query.assetLabel : '当前资产入口')
const initialScope = (mayApply && route.query.scope === 'mine') || !mayReview ? 'mine' : 'pending'
const { query, page, pageSize, total, rows, loading, load, reset } = useRemoteList(params => loginApprovals(approvalHistoryParams(params, historyTarget.value)), {
  scope: initialScope, status: initialScope === 'pending' ? 'PENDING' : '', protocol: route.query.protocol || ''
})
const statusType = status => ({ PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger' }[status] || 'info')
const formatTime = (row, column, value) => approvalTime(value)
const canDecide = row => query.scope === 'pending' && row.effectiveStatus === 'PENDING'
const apis = { ssh, database, desktop }
function changeScope(scope) {
  if (query.scope === scope) return
  const status = scope === 'pending' ? 'PENDING' : ''
  query.scope = scope
  if (query.status === status) reset()
  else query.status = status
}
function clearHistoryTarget() {
  const remainingQuery = { ...route.query }
  delete remainingQuery.endpointId
  delete remainingQuery.ipId
  delete remainingQuery.assetLabel
  void router.replace({ path: route.path, query: remainingQuery })
}
async function decide(row, approved) {
  const applicant = String(row.userId) === String(user.id) ? '你自己' : `用户 ${row.userId}`
  const confirmation = approved
    ? await ElMessageBox.confirm(`批准${applicant}使用 ${row.accountName} 访问 ${row.assetName}（${row.hostAddress}）？`, '登录审批').then(() => ({}), () => null)
    : await ElMessageBox.prompt('请填写拒绝原因', '拒绝审批', { inputType: 'textarea',
      inputValidator: value => (!!value?.trim() && value.length <= 500) || '请输入 1 至 500 字的拒绝原因' }).catch(() => null)
  if (!confirmation) return
  deciding.value = row.source + row.id
  try { await apis[row.source].decideApproval(row.id, approved, confirmation.value); ElMessage.success('审批已处理') }
  finally { deciding.value = ''; await load() }
}
async function withdraw(row) {
  if (!await ElMessageBox.confirm('撤销此登录申请？', '撤销申请').then(() => true, () => false)) return
  const cancelled = await apis[row.source].cancelApproval(row.id).then(() => true, () => false)
  if (cancelled) ElMessage.success('申请已撤销')
  await load()
}
let refreshTimer
function startRefresh() {
  if (refreshTimer) return
  refreshTimer = setInterval(() => { if (!document.hidden && !loading.value && !deciding.value) void load() }, 10000)
}
function stopRefresh() { clearInterval(refreshTimer); refreshTimer = undefined }
watch(() => route.query.protocol, value => { query.protocol = value || '' })
watch([() => route.query.scope, () => route.query.endpointId, () => route.query.ipId], ([scope]) => {
  if (route.name !== 'FortressLoginApprovals') return
  if (scope === 'mine' && mayApply && query.scope !== 'mine') changeScope('mine')
  else if (query.scope === 'mine') {
    if (historyTarget.value && query.status) query.status = ''
    else reset()
  }
})
onMounted(() => { void load(); startRefresh() })
onActivated(startRefresh)
onDeactivated(stopRefresh)
onBeforeUnmount(stopRefresh)
</script>
<style scoped>
.login-approval-refresh { margin-inline-start: auto; }
.pg-history-target { margin: 0 0 10px; }
</style>
