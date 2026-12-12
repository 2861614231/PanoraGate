<template>
  <div class="app-container pg-page">
    <div class="pg-page-body">
    <div class="toolbar">
      <el-radio-group v-model="query.status" size="small" aria-label="审批状态">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="PENDING">待审批</el-radio-button>
        <el-radio-button value="APPROVED">已通过</el-radio-button>
        <el-radio-button value="REJECTED">已拒绝</el-radio-button>
        <el-radio-button value="CONSUMED">已执行</el-radio-button>
        <el-radio-button value="EXPIRED">已过期</el-radio-button>
      </el-radio-group>
      <el-button class="command-approval-refresh" :loading="loading" @click="load">刷新</el-button>
    </div>
    <ListTable :data="rows" v-loading="loading">
      <el-table-column prop="applicantName" label="申请人" width="120" />
      <el-table-column label="目标" min-width="220"><template #default="{ row }"><div class="command-target" :title="`${row.assetName} · ${row.hostAddress}`">{{ row.assetName }} · {{ row.hostAddress }}</div><span class="muted command-account" :title="`${row.accountName} / ${row.protocol}`">{{ row.accountName }} / {{ row.protocol }}</span></template></el-table-column>
      <el-table-column label="命令" min-width="320"><template #default="{ row }"><el-tooltip :content="row.commandText" placement="top"><code class="command">{{ row.commandText }}</code></el-tooltip></template></el-table-column>
      <el-table-column prop="ruleName" label="命中规则" min-width="150" />
      <el-table-column label="状态" width="100"><template #default="{ row }"><el-tag :type="statusType(row.effectiveStatus)">{{ statusText(row.effectiveStatus) }}</el-tag></template></el-table-column>
      <el-table-column prop="createdAt" label="申请时间" width="170" />
      <el-table-column label="操作" width="140" fixed="right"><template #default="{ row }"><template v-if="row.effectiveStatus === 'PENDING' && new Date(row.expiresAt) > new Date() && String(row.applicantId) !== String(userId)"><el-button v-hasPermi="['fortress:command:approve']" link type="success" :loading="deciding === row.id" @click="decide(row, true)">通过</el-button><el-button v-hasPermi="['fortress:command:approve']" link type="danger" :loading="deciding === row.id" @click="decide(row, false)">拒绝</el-button></template><span v-else class="muted">已处理</span></template></el-table-column>
    </ListTable>
    <ListPagination v-model:page="page" v-model:page-size="pageSize" :total="total" />
    </div>
  </div>
</template>

<script setup name="FortressCommandApprovals">
import { useRemoteList } from '../usePagination'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import { commandApprovals } from '@/api/fortress/lists'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress'
import useUserStore from '@/store/modules/user'
const userId = computed(() => useUserStore().id)
const deciding = ref('')
const { query, rows, loading, page, pageSize, total, load } = useRemoteList(commandApprovals)
const statusText = value => ({ PENDING: '待审批', APPROVED: '已通过', REJECTED: '已拒绝', CONSUMED: '已执行', EXPIRED: '已过期' }[value] || value)
const statusType = value => ({ PENDING: 'warning', APPROVED: 'success', REJECTED: 'danger', CONSUMED: 'info' }[value] || 'info')
async function decide (row, approved) { await ElMessageBox.confirm(`${approved ? '通过' : '拒绝'}敏感命令“${row.commandText}”？`, '审批确认', { type: approved ? 'success' : 'warning' }); deciding.value = row.id; try { await api.decideCommandApproval(row.id, approved); ElMessage.success('审批已处理'); await load() } finally { deciding.value = '' } }
onMounted(load)
</script>

<style scoped>
.toolbar { flex-wrap:wrap; display: flex; align-items: center; gap: 10px; margin: 0 0 10px; }
.command-approval-refresh { margin-inline-start: auto; }
.command-target { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; line-height: 18px; }
.command-account { display: block; line-height: 14px; }
.muted { color: var(--el-text-color-secondary); font-size: 12px; }
.command { display: block; max-width: 320px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--el-color-danger); }
</style>
