<template>
  <div v-loading="loading">
    <h3>数据库运维策略</h3>
    <el-alert title="命令规则按提交的原文匹配，区分大小写；SQL 注释、存储过程与脚本内部操作无法用文本黑名单全面识别。请同时限制目标账号权限。" type="info" :closable="false" />
    <el-form label-width="110px" class="policy-form">
      <el-form-item label="命令模式"><el-radio-group v-model="policy.mode"><el-radio value="DENYLIST">黑名单（包含即拦截）</el-radio><el-radio value="ALLOWLIST">白名单（整行精确匹配）</el-radio></el-radio-group></el-form-item>
      <el-form-item label="规则列表"><el-input v-model="commandsText" type="textarea" :rows="5" placeholder="每行一条；空黑名单允许所有命令，空白名单拒绝所有非空命令" /></el-form-item>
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
import * as api from '@/api/fortress/database'
const props = defineProps({ endpointId: { type: String, required: true }, ips: { type: Array, required: true } })
const policy = ref({}), commandsText = ref(''), days = ref([]), dates = ref([]), loading = ref(true), saving = ref(false)
async function load() {
  loading.value = true
  try { const p = await api.databasePolicy(props.endpointId); policy.value = p.data; commandsText.value = JSON.parse(p.data.commandsJson).join('\n'); days.value = p.data.weekdays.split(','); dates.value = p.data.dateFrom && p.data.dateTo ? [p.data.dateFrom, p.data.dateTo] : [] } finally { loading.value = false }
}
async function savePolicy() {
  saving.value = true
  try { await api.saveDatabasePolicy(props.endpointId, { ...policy.value, commands: commandsText.value.split('\n').map(s => s.trim()).filter(Boolean), weekdays: [...days.value].sort().join(','), dateFrom: dates.value?.[0] || null, dateTo: dates.value?.[1] || null }); await load(); ElMessage.success('运维策略已保存') } finally { saving.value = false }
}
onMounted(load)
</script>
<style scoped>.key-form,.policy-form{margin-top:20px}.separator{margin:0 10px;color:#64748b;font-size:12px}</style>
