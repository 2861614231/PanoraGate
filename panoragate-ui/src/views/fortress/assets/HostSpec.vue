<template>
  <section v-loading="loading" class="host-spec">
    <el-alert v-if="failed" type="error" :closable="false" title="规格加载失败"><el-button link type="primary" @click="load">重试</el-button></el-alert>
    <template v-else>
      <el-descriptions v-if="!editing" :column="1" border>
        <el-descriptions-item v-for="field in fields" :key="field.key" :label="field.label">{{ spec[field.key] || '—' }}</el-descriptions-item>
      </el-descriptions>
      <el-form v-else :model="draft" label-width="110px" @submit.prevent="save">
        <el-form-item v-for="field in fields" :key="field.key" :label="field.label">
          <el-date-picker v-if="field.date" v-model="draft[field.key]" type="date" value-format="YYYY-MM-DD" :aria-label="field.label" />
          <el-input-number v-else-if="field.number" v-model="draft[field.key]" :min="1" :max="65535" :precision="0" :aria-label="field.label" />
          <el-input v-else v-model="draft[field.key]" :maxlength="field.max || 128" :aria-label="field.label" />
        </el-form-item>
      </el-form>
      <div v-if="canEdit && !loading" class="spec-actions">
        <template v-if="editing"><el-button :disabled="saving" @click="editing = false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存规格</el-button></template>
        <el-button v-else type="primary" plain @click="edit">编辑规格</el-button>
      </div>
    </template>
  </section>
</template>

<script setup>
import { ElMessage } from 'element-plus'
import { getHostSpec, saveHostSpec } from '@/api/fortress'

const props = defineProps({ assetId: { type: String, required: true }, canEdit: Boolean })
const fields = [
  { key: 'serialNumber', label: 'SN' }, { key: 'manufacturer', label: '制造商' },
  { key: 'deviceModel', label: '设备型号' }, { key: 'systemName', label: '系统名称' },
  { key: 'cpuModel', label: 'CPU 型号' }, { key: 'cpuCores', label: 'CPU 核心数', number: true },
  { key: 'cpuThreads', label: 'CPU 线程数', number: true }, { key: 'cpuSpeed', label: 'CPU 速率', max: 64 },
  { key: 'memorySize', label: '内存', max: 64 }, { key: 'diskSize', label: '磁盘', max: 64 },
  { key: 'uploadBandwidth', label: '上行带宽', max: 64 }, { key: 'downloadBandwidth', label: '下行带宽', max: 64 },
  { key: 'publicAddress', label: '公网地址' }, { key: 'privateAddress', label: '私网地址' },
  { key: 'ownerName', label: '负责人' }, { key: 'provisionedOn', label: '创建时间', date: true },
  { key: 'expiresOn', label: '到期时间', date: true }
]
const spec = ref({}), draft = ref({})
const loading = ref(true), failed = ref(false), editing = ref(false), saving = ref(false)
async function load() {
  loading.value = true
  failed.value = false
  try { spec.value = (await getHostSpec(props.assetId)).data || {} }
  catch { failed.value = true }
  finally { loading.value = false }
}
function edit() { draft.value = { ...spec.value }; editing.value = true }
async function save() {
  if (saving.value) return
  if (draft.value.provisionedOn && draft.value.expiresOn && draft.value.expiresOn < draft.value.provisionedOn) {
    ElMessage.warning('到期时间不能早于创建时间')
    return
  }
  const values = Object.fromEntries(fields.map(({ key }) => {
    const value = draft.value[key]
    return [key, typeof value === 'string' ? value.trim() || null : value ?? null]
  }))
  saving.value = true
  try {
    await saveHostSpec(props.assetId, values)
    spec.value = values
    editing.value = false
    ElMessage.success('规格已保存')
  } finally { saving.value = false }
}
onMounted(load)
</script>

<style scoped>
.host-spec { max-width: 690px; }
.host-spec :deep(.el-descriptions__label) { width: 130px; color: var(--el-text-color-secondary); }
.host-spec :deep(.el-descriptions__content) { overflow-wrap: anywhere; }
.spec-actions { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
