<template>
  <div v-if="desktop.length" class="desktop-grants">
    <span>桌面交换权限</span>
    <el-button v-for="g in desktop" :key="g.id" link :type="g.clipboardUpload || g.clipboardDownload || g.rdpDrive ? 'primary' : 'info'" :disabled="disabled" @click="edit(g)">
      {{ g.protocol.toUpperCase() }} · {{ g.account || '手动登录' }} · {{ g.sharedIps ? '全部 IP' : g.ipAddress }}
    </el-button>
    <el-dialog v-model="open" title="桌面交换权限" append-to-body width="min(480px, 94vw)">
      <template v-if="current">
        <p>{{ current.assetName }} · {{ current.protocol.toUpperCase() }} · {{ current.account || '所有手动登录账号' }}</p>
        <el-checkbox v-model="form.clipboardUpload">允许本机文本粘贴到远程桌面</el-checkbox>
        <el-checkbox v-model="form.clipboardDownload">允许远程桌面文本复制到本机</el-checkbox>
        <el-checkbox v-if="current.protocol === 'rdp'" v-model="form.rdpDrive">允许映射该会话的文件交换盘</el-checkbox>
        <el-alert type="info" :closable="false" :title="current.protocol === 'vnc' ? 'VNC 文件管理需另行授权同一主机 IP 的 SSH 账号和 SFTP 路径。' : '交换盘仅映射本次连接的临时目录。目标系统须允许驱动器重定向。'" />
        <p>权限变更会断开受影响的在线桌面会话。</p>
      </template>
      <template #footer><el-button @click="open = false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存</el-button></template>
    </el-dialog>
  </div>
</template>
<script setup>
import { ElMessage } from 'element-plus'
import { saveDesktopExchange } from '@/api/fortress/desktop'
const props = defineProps({ grants: Array, protocol: String, disabled: Boolean })
const emit = defineEmits(['saved'])
const desktop = computed(() => props.grants.filter(g => ['rdp', 'vnc'].includes(g.protocol) && (!props.protocol || props.protocol === g.protocol)))
const current = ref(), form = ref({}), open = ref(false), saving = ref(false)
function edit(grant) {
  current.value = grant
  form.value = { clipboardUpload: !!grant.clipboardUpload, clipboardDownload: !!grant.clipboardDownload, rdpDrive: !!grant.rdpDrive }
  open.value = true
}
async function save() {
  saving.value = true
  try {
    await saveDesktopExchange(current.value, form.value)
    open.value = false
    ElMessage.success('桌面交换权限已更新')
    emit('saved')
  } finally { saving.value = false }
}
</script>
<style scoped>
.desktop-grants { display:flex; flex-wrap:wrap; align-items:center; gap:10px; margin-top:8px; font-size:12px; }
.el-checkbox { display:flex; }
.el-alert { margin-top:12px; }
</style>
