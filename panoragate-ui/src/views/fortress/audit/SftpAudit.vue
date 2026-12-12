<template>
  <el-drawer v-model="open" title="文件审计" size="min(1060px, 95vw)">
    <p>{{ session?.assetName }} · {{ session?.hostAddress }} · {{ session?.accountName }} · {{ session?.userName }}</p>
    <el-button @click="show(session)" :loading="loading">刷新记录</el-button>
    <el-table :data="rows" v-loading="loading" row-key="id">
      <el-table-column type="expand"><template #default="{ row }"><div class="details">路径：{{ row.sourcePath }} {{ row.targetPath ? ' → ' + row.targetPath : '' }}<br />授权 ID：{{ row.grantId }} · 完成时间：{{ row.endedAt || '—' }}<br />SHA-256：{{ row.sha256 || '—' }}</div></template></el-table-column>
      <el-table-column prop="startedAt" label="开始时间" width="185" />
      <el-table-column label="操作" width="100"><template #default="{ row }">{{ verbs[row.operation] || row.operation }}</template></el-table-column>
      <el-table-column prop="sourcePath" label="远程路径" min-width="220" show-overflow-tooltip />
      <el-table-column prop="transferredBytes" label="已传输字节" width="125" />
      <el-table-column label="结果" width="100"><template #default="{ row }">{{ states[row.status] || row.status }}</template></el-table-column>
    </el-table>
    <el-button v-if="more" :loading="loading" @click="load(rows.at(-1).id)">加载更早记录</el-button>
  </el-drawer>
</template>
<script setup>
import { fileEvents } from '@/api/fortress/sftp'
const verbs = { LIST: '浏览', UPLOAD: '上传', DOWNLOAD: '下载', DELETE: '删除', RENAME: '重命名', MKDIR: '新建目录' }
const states = { RUNNING: '进行中', SUCCESS: '成功', CANCELLED: '取消', DENIED: '拒绝', FAILED: '失败', INTERRUPTED: '中断' }
const open = ref(false), session = ref(), rows = ref([]), loading = ref(false), more = ref(false)
let request = 0
function show(row) { session.value = row; open.value = true; rows.value = []; more.value = false; load() }
async function load(before) {
  const key = ++request
  loading.value = true
  try {
    const { data } = await fileEvents(session.value.id, before)
    if (key === request) { rows.value.push(...data); more.value = data.length === 100 }
  } finally { if (key === request) loading.value = false }
}
defineExpose({ show })
</script>
<style scoped>.details { padding:12px; overflow-wrap:anywhere; }</style>
