<template>
  <section class="authorization-panel" aria-label="角色成员">
    <div class="pg-list-toolbar">
      <div class="pg-list-filters">
        <el-input v-model="memberKeyword" clearable prefix-icon="Search" placeholder="搜索用户名或姓名" aria-label="搜索已授权用户" />
      </div>
      <div class="panel-actions">
        <el-button icon="Refresh" :loading="membersLoading" @click="loadMembers">刷新</el-button>
        <el-button v-if="canEdit" type="primary" icon="Plus" :disabled="memberSaving" @click="openMemberDrawer">添加用户</el-button>
      </div>
    </div>

    <div v-if="canEdit && selectedMembers.length" class="selection-bar">
      <span>已选 {{ selectedMembers.length }} 人</span>
      <el-button link type="danger" :loading="memberSaving" @click="removeSelected">批量移除</el-button>
    </div>

    <ListTable ref="memberTable" v-loading="membersLoading" :data="memberRows" row-key="userId" :empty-text="membersError ? '成员加载失败，请刷新重试' : memberEmptyText"
      @selection-change="selectedMembers = $event">
      <el-table-column v-if="canEdit" type="selection" width="48" />
      <el-table-column prop="userName" label="用户名" min-width="180" show-overflow-tooltip />
      <el-table-column prop="nickName" label="姓名" min-width="160" show-overflow-tooltip />
      <el-table-column v-if="canEdit" label="操作" width="80" fixed="right">
        <template #default="{ row }"><el-button link type="danger" :disabled="memberSaving" @click="removeMember(row)">移除</el-button></template>
      </el-table-column>
    </ListTable>
    <ListPagination v-model:page="memberPage" v-model:page-size="memberSize" :total="memberCount" />

    <el-drawer v-model="memberDrawer" title="添加用户" size="min(560px, 96vw)" append-to-body destroy-on-close
      :close-on-click-modal="false" :close-on-press-escape="!memberSaving" :show-close="!memberSaving">
      <div class="drawer-content">
        <p class="drawer-tip">只显示尚未授权的启用用户，可跨页勾选，单次最多添加 100 人。</p>
        <el-input v-model="candidateKeyword" clearable prefix-icon="Search" maxlength="100" placeholder="搜索用户名或姓名" aria-label="搜索用户" />
        <el-table v-loading="usersLoading" class="candidate-table" :data="users" row-key="userId" height="100%"
          :empty-text="usersError ? '候选用户加载失败' : '没有匹配的启用用户'">
          <el-table-column label="选择" width="56">
            <template #default="{ row }">
              <el-checkbox :model-value="candidateSelection.has(row.userId)" :aria-label="`选择 ${row.userName}`"
                :disabled="memberSaving || (candidateSelection.size >= 100 && !candidateSelection.has(row.userId))"
                @change="checked => selectCandidate(row, checked)" />
            </template>
          </el-table-column>
          <el-table-column prop="userName" label="用户名" min-width="150" show-overflow-tooltip />
          <el-table-column prop="nickName" label="姓名" min-width="120" show-overflow-tooltip />
        </el-table>
        <el-button v-if="usersError" @click="searchUsers">重试</el-button>
        <ListPagination v-model:page="candidatePage" v-model:page-size="candidateSize" :total="candidateTotal" />
      </div>
      <template #footer>
        <div class="drawer-footer">
          <span>已选 {{ candidateSelection.size }} 人 <el-button v-if="candidateSelection.size" link :disabled="memberSaving" @click="candidateSelection.clear()">清空</el-button></span>
          <div>
            <el-button :disabled="memberSaving" @click="memberDrawer = false">取消</el-button>
            <el-button type="primary" :loading="memberSaving" :disabled="!candidateSelection.size" @click="addMembers">确认添加</el-button>
          </div>
        </div>
      </template>
    </el-drawer>
  </section>
</template>

<script setup>
import { ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress'
import ListPagination from '../components/ListPagination.vue'
import ListTable from '../components/ListTable.vue'
import { useClientPagination } from '../usePagination'

const props = defineProps({ roleId: { type: [Number, String], required: true }, canEdit: Boolean })
const members = ref([]), users = ref([]), candidateSelection = ref(new Set()), selectedMembers = ref([])
const memberTable = ref()
const memberKeyword = ref(''), candidateKeyword = ref('')
const candidatePage = ref(1), candidateSize = ref(20), candidateTotal = ref(0)
const membersLoading = ref(false), usersLoading = ref(false), usersError = ref(false), membersError = ref(false), memberSaving = ref(false), memberDrawer = ref(false)
const filteredMembers = computed(() => {
  const keyword = memberKeyword.value.trim().toLowerCase()
  if (!keyword) return members.value
  return members.value.filter(user => [user.userName, user.nickName].some(value => String(value ?? '').toLowerCase().includes(keyword)))
})
const { page: memberPage, pageSize: memberSize, total: memberCount, pageRows: memberRows } = useClientPagination(filteredMembers, [memberKeyword])
const memberEmptyText = computed(() => memberKeyword.value.trim() ? '没有匹配的用户' : '暂无角色成员')

async function loadMembers() {
  if (membersLoading.value) return
  membersLoading.value = true
  membersError.value = false
  selectedMembers.value = []
  memberTable.value?.clearSelection()
  try {
    const { data } = await api.members(props.roleId)
    members.value = data || []
  } catch {
    members.value = []
    membersError.value = true
  } finally {
    membersLoading.value = false
  }
}

let usersRequest = 0, searchTimer
async function searchUsers() {
  if (!memberDrawer.value) return
  clearTimeout(searchTimer)
  const request = ++usersRequest
  usersLoading.value = true
  usersError.value = false
  users.value = []
  try {
    const { data } = await api.memberCandidates(props.roleId, {
      keyword: candidateKeyword.value.trim(), pageNum: candidatePage.value, pageSize: candidateSize.value
    })
    if (request !== usersRequest) return
    users.value = data.items
    candidateTotal.value = data.total
    const last = Math.max(1, Math.ceil(data.total / candidateSize.value))
    if (candidatePage.value > last) candidatePage.value = last
  } catch {
    if (request === usersRequest) usersError.value = true
  } finally {
    if (request === usersRequest) usersLoading.value = false
  }
}

function openMemberDrawer() {
  candidateKeyword.value = ''
  candidatePage.value = 1
  candidateTotal.value = 0
  candidateSelection.value = new Set()
  memberDrawer.value = true
}

function selectCandidate(user, checked) {
  if (!checked) candidateSelection.value.delete(user.userId)
  else if (candidateSelection.value.size < 100) candidateSelection.value.add(user.userId)
}

watch(memberDrawer, open => {
  if (open) searchUsers()
  else { usersRequest++; clearTimeout(searchTimer) }
})
watch(candidateKeyword, () => {
  if (!memberDrawer.value) return
  usersRequest++
  usersLoading.value = true
  users.value = []
  clearTimeout(searchTimer)
  searchTimer = setTimeout(() => {
    if (candidatePage.value === 1) searchUsers()
    else candidatePage.value = 1
  }, 250)
})
watch([candidatePage, candidateSize], searchUsers)

async function addMembers() {
  if (memberSaving.value || !candidateSelection.value.size) return
  memberSaving.value = true
  try {
    await api.addMembers(props.roleId, [...candidateSelection.value])
    memberDrawer.value = false
    await loadMembers()
  } catch {
    // The shared request handler displays the service error.
  } finally {
    memberSaving.value = false
  }
}

async function removeSelected() {
  if (memberSaving.value || !selectedMembers.value.length) return
  const ids = selectedMembers.value.map(user => user.userId)
  memberSaving.value = true
  try {
    const confirmed = await ElMessageBox.confirm(`确定移除选中的 ${ids.length} 名用户？`, '批量移除用户', { type: 'warning' }).catch(() => false)
    if (!confirmed) return
    await api.removeMembers(props.roleId, ids)
    await loadMembers()
  } catch {
    // The shared request handler displays the service error.
  } finally {
    memberSaving.value = false
  }
}

async function removeMember(row) {
  if (memberSaving.value) return
  memberSaving.value = true
  try {
    const confirmed = await ElMessageBox.confirm(`移除成员“${row.userName}”？`, '移除成员', { type: 'warning' }).catch(() => false)
    if (!confirmed) return
    await api.removeMember(props.roleId, row.userId)
    await loadMembers()
  } catch {
    // The shared request handler displays the service error.
  } finally {
    memberSaving.value = false
  }
}

onMounted(() => {
  loadMembers()
})
onBeforeUnmount(() => { usersRequest++; clearTimeout(searchTimer) })
</script>

<style scoped>
.authorization-panel { min-width: 0; }
.panel-actions, .selection-bar, .drawer-footer { display: flex; align-items: center; gap: 8px; }
.drawer-tip { margin: 6px 0 0; color: var(--pg-muted); font-size: 12px; }
.panel-actions { flex-wrap: wrap; justify-content: flex-end; margin-inline-start: auto; }
.selection-bar { justify-content: space-between; min-height: 34px; padding: 0 10px; margin-bottom: 8px; border: 1px solid var(--el-color-primary-light-7); border-radius: 4px; color: var(--el-color-primary); background: var(--pg-accent-soft); font-size: 12px; }
.drawer-content { display: flex; flex-direction: column; gap: 12px; height: 100%; }
.candidate-table { flex: 1; min-height: 0; }
.drawer-footer { justify-content: space-between; }
</style>
