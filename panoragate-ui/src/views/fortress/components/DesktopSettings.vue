<template>
  <div v-loading="loading">
    <h3>桌面运维策略</h3>
    <el-alert title="桌面会话强制录像。复制粘贴和 RDP 交换盘按账号单独授权，VNC 文件使用同主机 SFTP；不将键盘文字当作命令审计。" type="info" :closable="false" />
    <el-form label-width="110px" class="policy-form">
      <el-form-item label="时区"><el-input v-model="policy.zoneId" placeholder="Asia/Shanghai" /></el-form-item>
      <el-form-item label="允许星期"><el-checkbox-group v-model="days"><el-checkbox v-for="(day, index) in ['一','二','三','四','五','六','日']" :key="index" :value="String(index + 1)">周{{ day }}</el-checkbox></el-checkbox-group></el-form-item>
      <el-form-item label="同日时段"><el-time-select v-model="policy.timeStart" start="00:00" step="00:01" end="23:59" placeholder="开始" /><span class="separator">至</span><el-time-select v-model="policy.timeEnd" start="00:00" step="00:01" end="23:59" placeholder="结束" /></el-form-item>
      <el-form-item label="允许日期"><el-date-picker v-model="dates" type="daterange" value-format="YYYY-MM-DD" start-placeholder="不限开始日期" end-placeholder="不限结束日期" /></el-form-item>
      <el-form-item label="登录前审批"><el-switch v-model="policy.approvalRequired" /><span class="separator">申请 10 分钟内有效，每次批准限一次连接；申请人不能自批。</span></el-form-item>
      <el-form-item><el-button type="primary" :loading="saving" @click="savePolicy">保存策略</el-button><span class="separator">变更策略会终止受影响的在线会话。</span></el-form-item>
    </el-form>
  </div>
</template>
<script setup>
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress/desktop'
const props = defineProps({ endpointId: { type: String, required: true }, ips: { type: Array, required: true } })
const policy = ref({}), days = ref([]), dates = ref([]), loading = ref(true), saving = ref(false)
async function load() {
  loading.value = true
  try { const p = await api.desktopPolicy(props.endpointId); policy.value = p.data; days.value = p.data.weekdays.split(','); dates.value = p.data.dateFrom && p.data.dateTo ? [p.data.dateFrom, p.data.dateTo] : [] } finally { loading.value = false }
}
async function savePolicy() {
  saving.value = true
  try { await api.saveDesktopPolicy(props.endpointId, { ...policy.value, weekdays: [...days.value].sort().join(','), dateFrom: dates.value?.[0] || null, dateTo: dates.value?.[1] || null }); await load(); ElMessage.success('运维策略已保存') } finally { saving.value = false }
}
onMounted(load)
</script>
<style scoped>.key-form,.policy-form{margin-top:20px}.separator{margin:0 10px;color:#64748b;font-size:12px}</style>
