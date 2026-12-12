<template>
  <div v-loading="loading">
    <h3>SSH 主机指纹</h3>
    <el-alert title="请从可信渠道核对并登记当前 IP 和端口的 SHA256 指纹。已登记时 SSH 会在认证前校验；未登记时仅允许普通终端，禁止 SFTP。" type="warning" :closable="false" show-icon />
    <el-table :data="keys"><el-table-column prop="hostAddress" label="IP" width="160" /><el-table-column prop="port" label="端口" width="80" /><el-table-column prop="fingerprint" label="SHA256 指纹" min-width="330" /><el-table-column width="70"><template #default="{ row }"><el-button link type="danger" @click="removeKey(row)">删除</el-button></template></el-table-column></el-table>
    <el-form label-width="100px" class="key-form"><el-form-item label="资产 IP"><el-select v-model="key.ipId"><el-option v-for="ip in ips" :key="ip.id" :value="ip.id" :label="ip.ipAddress" /></el-select></el-form-item><el-form-item label="SHA256 指纹"><el-input v-model="key.fingerprint" placeholder="SHA256:..." maxlength="64" /></el-form-item><el-form-item><el-button :loading="saving" @click="saveKey">登记 / 替换指纹</el-button></el-form-item></el-form>
    <h3>运维策略</h3>
    <el-alert title="命令规则按终端回显整行判断；编辑器内操作、脚本内部命令不能逐条过滤。严格受限场景请同时限制目标账号权限。" type="info" :closable="false" />
    <el-form label-width="110px" class="policy-form">
      <el-form-item label="命令模式"><el-radio-group v-model="policy.mode"><el-radio value="DENYLIST">黑名单（包含即拦截）</el-radio><el-radio value="ALLOWLIST">白名单（整行精确匹配）</el-radio></el-radio-group></el-form-item>
      <el-form-item label="规则列表"><el-input v-model="commandsText" type="textarea" :rows="5" placeholder="每行一条；空黑名单允许所有命令，空白名单拒绝所有非空命令" /></el-form-item>
      <el-form-item label="时区"><el-input v-model="policy.zoneId" placeholder="Asia/Shanghai" /></el-form-item>
      <el-form-item label="允许星期"><el-checkbox-group v-model="days"><el-checkbox v-for="(day, index) in ['一','二','三','四','五','六','日']" :key="index" :value="String(index + 1)">周{{ day }}</el-checkbox></el-checkbox-group></el-form-item>
      <el-form-item label="同日时段"><el-time-select v-model="policy.timeStart" start="00:00" step="00:01" end="23:59" placeholder="开始" /><span class="separator">至</span><el-time-select v-model="policy.timeEnd" start="00:00" step="00:01" end="23:59" placeholder="结束" /></el-form-item>
      <el-form-item label="允许日期"><el-date-picker v-model="dates" type="daterange" value-format="YYYY-MM-DD" start-placeholder="不限开始日期" end-placeholder="不限结束日期" /></el-form-item>
      <el-form-item label="登录前审批"><el-switch v-model="policy.approvalRequired" /><span class="separator">申请 10 分钟内有效，每次批准限一次连接；申请人不能自批。</span></el-form-item>
      <el-form-item><el-button type="primary" :loading="saving" @click="savePolicy">保存策略</el-button><span class="separator">变更策略或指纹会终止受影响的在线会话。</span></el-form-item>
    </el-form>
  </div>
</template>
<script setup>
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '@/api/fortress/ssh'
const props = defineProps({ endpointId: { type: String, required: true }, ips: { type: Array, required: true } })
const keys = ref([]), key = ref({ ipId: props.ips[0]?.id, fingerprint: '' }), policy = ref({}), commandsText = ref(''), days = ref([]), dates = ref([]), loading = ref(true), saving = ref(false)
async function load() {
  loading.value = true
  try { const [k, p] = await Promise.all([api.hostKeys(props.endpointId), api.sshPolicy(props.endpointId)]); keys.value = k.data; policy.value = p.data; commandsText.value = JSON.parse(p.data.commandsJson).join('\n'); days.value = p.data.weekdays.split(','); dates.value = p.data.dateFrom && p.data.dateTo ? [p.data.dateFrom, p.data.dateTo] : [] } finally { loading.value = false }
}
async function saveKey() { saving.value = true; try { await api.saveHostKey(props.endpointId, key.value); key.value.fingerprint = ''; await load(); ElMessage.success('主机指纹已保存') } finally { saving.value = false } }
async function removeKey(row) { await ElMessageBox.confirm(`删除 ${row.hostAddress}:${row.port} 的可信指纹并终止受影响会话？`); await api.deleteHostKey(props.endpointId, row.assetIpId); await load() }
async function savePolicy() {
  saving.value = true
  try { await api.saveSshPolicy(props.endpointId, { ...policy.value, commands: commandsText.value.split('\n').map(s => s.trim()).filter(Boolean), weekdays: [...days.value].sort().join(','), dateFrom: dates.value?.[0] || null, dateTo: dates.value?.[1] || null }); await load(); ElMessage.success('运维策略已保存') } finally { saving.value = false }
}
onMounted(load)
</script>
<style scoped>.key-form,.policy-form{margin-top:20px}.separator{margin:0 10px;color:#64748b;font-size:12px}</style>
