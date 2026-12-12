<template>
  <div v-if="ssh.length" class="file-grants">
    <span>SFTP 文件权限</span>
    <el-button v-for="g in ssh" :key="g.id" link :type="g.sftpRoot ? 'primary' : 'info'" :disabled="disabled" @click="edit(g)">
      {{ g.account || '手动登录' }} · {{ g.sharedIps ? '全部 IP' : g.ipAddress }} · {{ g.sftpRoot || '未启用' }}
    </el-button>
    <el-dialog v-model="open" title="SFTP 文件权限" append-to-body width="min(520px, 94vw)">
      <el-form v-if="current" label-position="top" @submit.prevent="save">
        <p>{{ current.assetName }} · {{ current.account || '手动登录（适用于所有手动输入的账号）' }} · {{ current.sharedIps ? '全部 IP' : current.ipAddress }}</p>
        <el-switch v-model="enabled" active-text="允许 Web SFTP" />
        <template v-if="enabled">
          <el-form-item label="授权根目录" required><el-input v-model="root" placeholder="如 /srv/releases" maxlength="1024" /></el-form-item>
          <el-form-item label="排除路径（每行一个绝对路径，最多 12 条）"><el-input type="textarea" v-model="excluded" :rows="3" /></el-form-item>
          <el-checkbox-group v-model="actions">
            <el-checkbox v-for="(label, key) in labels" :key="key" :value="key" :disabled="key === 'LIST' || key === 'OVERWRITE' && !actions.includes('UPLOAD')">{{ label }}</el-checkbox>
          </el-checkbox-group>
          <el-alert type="info" :closable="false" title="需先在主机 SSH 设置中登记指纹。此范围仅限制文件面板，不会限制 Shell 内的命令。" />
        </template>
      </el-form>
      <template #footer><el-button @click="open = false">取消</el-button><el-button type="primary" :loading="saving" :disabled="enabled && !root.trim()" @click="save">保存</el-button></template>
    </el-dialog>
  </div>
</template>
<script setup>
import { saveFileGrant } from '@/api/fortress/sftp'
import { ElMessage } from 'element-plus'
const props = defineProps({ grants: Array, disabled: Boolean })
const emit = defineEmits(['saved'])
const labels = { LIST: '浏览', DOWNLOAD: '下载', UPLOAD: '上传', OVERWRITE: '覆盖文件', MKDIR: '新建目录', RENAME: '重命名', DELETE: '删除' }
const ssh = computed(() => props.grants.filter(g => g.protocol === 'ssh'))
const current = ref(), open = ref(false), saving = ref(false), enabled = ref(false), root = ref(''), excluded = ref(''), actions = ref([])
function edit(g) {
  current.value = g
  enabled.value = !!g.sftpRoot
  root.value = g.sftpRoot || ''
  excluded.value = g.sftpExclusions || ''
  actions.value = g.sftpActions?.split(',') || ['LIST']
  open.value = true
}
async function save() {
  if (saving.value) return
  saving.value = true
  try {
    const allowed = actions.value.filter(key => key !== 'OVERWRITE' || actions.value.includes('UPLOAD'))
    await saveFileGrant(current.value, enabled.value ? { root: root.value.trim(), actions: allowed,
      exclusions: excluded.value.split('\n').map(s => s.trim()).filter(Boolean) } : { root: null })
    open.value = false
    ElMessage.success('文件权限已更新')
    emit('saved')
  } finally { saving.value = false }
}
</script>
<style scoped>
.file-grants { display:flex; align-items:center; gap:10px; flex-wrap:wrap; margin-top:8px; font-size:12px; }
.el-switch, .el-checkbox-group { margin-bottom:14px; }
</style>
