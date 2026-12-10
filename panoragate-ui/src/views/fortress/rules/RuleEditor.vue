<template>
  <el-dialog :model-value="modelValue" :title="title" width="720px" class="pg-rule-editor" align-center destroy-on-close :close-on-click-modal="false" @update:model-value="emit('update:modelValue', $event)">
    <el-alert v-if="dictionaryError" :title="dictionaryError" type="error" :closable="false" show-icon><el-button link type="primary" @click="emit('refresh-dictionaries')">重试</el-button></el-alert>
    <el-form ref="formRef" :model="form" :rules="formRules" label-position="top" @submit.prevent>
      <div class="rule-basic-grid">
        <el-form-item class="rule-basic-wide" label="规则名称" prop="ruleName"><el-input v-model="form.ruleName" maxlength="128" placeholder="请输入规则名称" /></el-form-item>
        <el-form-item class="rule-basic-wide" label="规则类型" prop="ruleType">
          <el-radio-group v-if="ruleTypes.length" :model-value="form.ruleType" class="rule-type-options"
            :disabled="dictionaryLoading || (!global && !!rule)" @update:model-value="changeType">
            <el-radio-button v-for="item in ruleTypes" :key="item.value" :value="item.value" :disabled="item.disabled">{{ item.label }}</el-radio-button>
          </el-radio-group>
          <span v-else class="rule-type-hint" role="status">{{ dictionaryLoading ? '正在加载规则类型…' : '暂无可用的规则类型' }}</span>
        </el-form-item>
        <el-form-item label="优先级"><el-input-number v-model="form.priority" :min="0" :max="9999" controls-position="right" /></el-form-item>
        <el-form-item label="启用状态"><el-switch v-model="form.enabled" active-text="启用" /></el-form-item>
      </div>
      <div v-if="form.ruleType" class="rule-section-title">规则配置</div>
      <template v-if="isCommandType(form.ruleType)">
        <div class="rule-field-grid">
          <el-form-item label="匹配方式"><el-select v-model="form.content.matchMode"><el-option v-for="item in matchOptions" :key="item.value" :value="item.value" :label="item.label" :disabled="item.disabled" /></el-select></el-form-item>
          <el-form-item label="适用协议"><el-select v-model="form.content.protocols" multiple clearable collapse-tags collapse-tags-tooltip placeholder="全部协议"><el-option v-for="item in protocolOptions" :key="item.value" :value="item.value" :label="item.label" :disabled="item.disabled" /></el-select></el-form-item>
        </div>
        <el-form-item label="命令模式" required :error="contentError">
          <div class="rule-pattern-editor">
            <div class="rule-pattern-input"><el-input v-model="patternInput" type="textarea" :rows="2" placeholder="输入命令，按回车添加；可按行批量粘贴" aria-label="命令模式" @keydown.enter.exact.prevent="addPatterns" /><el-button icon="Plus" @click="addPatterns">添加</el-button></div>
            <div v-if="quickCommands.length" class="rule-quick-commands"><span>{{ form.ruleType === 'COMMAND_WHITELIST' ? '常用命令' : '高危命令' }}</span><el-button v-for="command in quickCommands" :key="command.value" size="small" :type="form.content.patterns.includes(command.value) ? 'primary' : ''" plain @click="addQuickPattern(command.value)">{{ command.label }}</el-button></div>
            <div v-if="form.content.patterns.length" class="rule-pattern-tags"><el-tag v-for="(pattern, index) in form.content.patterns" :key="pattern + index" :type="form.ruleType === 'COMMAND_WHITELIST' ? 'success' : 'danger'" closable disable-transitions @close="form.content.patterns.splice(index, 1)">{{ pattern }}</el-tag></div>
          </div>
        </el-form-item>
      </template>
      <template v-if="form.ruleType === 'PASS'">
        <div class="rule-field-grid">
          <el-form-item label="最小长度"><el-input-number v-model="form.content.minLength" :min="1" :max="2147483647" controls-position="right" /></el-form-item>
          <el-form-item label="大写字母至少"><el-input-number v-model="form.content.minUpper" :min="0" :max="2147483647" controls-position="right" /></el-form-item>
          <el-form-item label="小写字母至少"><el-input-number v-model="form.content.minLower" :min="0" :max="2147483647" controls-position="right" /></el-form-item>
          <el-form-item label="数字至少"><el-input-number v-model="form.content.minDigit" :min="0" :max="2147483647" controls-position="right" /></el-form-item>
          <el-form-item label="特殊字符至少"><el-input-number v-model="form.content.minSpecial" :min="0" :max="2147483647" controls-position="right" /></el-form-item>
        </div>
        <el-form-item label="允许计数的特殊字符">
          <el-input v-model="form.content.specialChars" :maxlength="MAX_SPECIAL_CHARS_LENGTH" placeholder="例如 !@#$%^&*" aria-label="允许计数的特殊字符" />
          <div v-if="specialCharOptions.length" class="rule-special-chars" role="group" aria-label="快捷选择特殊字符">
            <span>快捷选择</span>
            <el-checkbox v-for="item in specialCharOptions" :key="item.value" size="small" border
              :model-value="form.content.specialChars.includes(item.value)"
              :disabled="!form.content.specialChars.includes(item.value) && form.content.specialChars.length + item.value.length > MAX_SPECIAL_CHARS_LENGTH"
              @update:model-value="checked => form.content.specialChars = selectSpecialChar(form.content.specialChars, item.value, checked)">{{ item.label }}</el-checkbox>
          </div>
        </el-form-item>
      </template>
      <template v-if="form.ruleType === 'DATE'">
        <el-form-item label="限制方式"><el-radio-group v-model="form.content.mode"><el-radio v-for="item in dateModeOptions" :key="item.value" :value="item.value" :disabled="item.disabled">{{ item.label }}</el-radio></el-radio-group></el-form-item>
        <el-form-item label="日期段" required><div class="rule-ranges"><div v-for="(range, index) in form.content.dateRanges" :key="index" class="rule-range-row"><el-date-picker v-model="form.content.dateRanges[index]" type="daterange" value-format="YYYY-MM-DD" range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" :aria-label="`日期段 ${index + 1}`" /><el-button icon="Delete" link type="danger" :aria-label="`删除日期段 ${index + 1}`" @click="form.content.dateRanges.splice(index, 1)" /></div><el-button icon="Plus" plain @click="form.content.dateRanges.push(null)">添加日期段</el-button></div></el-form-item>
      </template>
      <el-form-item v-if="form.ruleType === 'CYCLE'" label="允许登录的星期" required><el-checkbox-group v-model="form.content.weekDays" class="rule-weekdays"><el-checkbox v-for="item in weekOptions" :key="item.value" :value="item.value" :disabled="item.disabled" border>{{ item.label }}</el-checkbox></el-checkbox-group></el-form-item>
      <el-form-item v-if="form.ruleType === 'TIME'" label="允许登录的时间段" required><div class="rule-ranges"><div v-for="(range, index) in form.content.timeRanges" :key="index" class="rule-range-row"><el-time-picker v-model="form.content.timeRanges[index][0]" format="HH:mm:ss" value-format="HH:mm:ss" placeholder="开始时间" :aria-label="`时间段 ${index + 1} 开始时间`" /><span>至</span><el-time-picker v-model="form.content.timeRanges[index][1]" format="HH:mm:ss" value-format="HH:mm:ss" placeholder="结束时间" :aria-label="`时间段 ${index + 1} 结束时间`" /><el-button icon="Delete" link type="danger" :aria-label="`删除时间段 ${index + 1}`" @click="form.content.timeRanges.splice(index, 1)" /></div><el-button icon="Plus" plain @click="form.content.timeRanges.push(['', ''])">添加时间段</el-button></div></el-form-item>
      <el-form-item v-if="['DATE', 'CYCLE', 'TIME'].includes(form.ruleType)" label="时区"><el-select v-model="form.content.zoneId" filterable allow-create default-first-option><el-option v-for="zone in zoneOptions" :key="zone.value" :label="zone.label" :value="zone.value" /></el-select></el-form-item>
      <template v-if="isApprovalType(form.ruleType)">
        <el-alert v-if="global" type="info" :closable="false" :title="`审核人沿用用户角色绑定的${form.ruleType === 'COMMAND_APPROVAL' ? '敏感命令' : '登录'}审批规则组`" />
        <div v-else class="rule-field-grid">
          <el-form-item label="审核人" required :error="auditorError">
            <RuleAuditorPicker v-if="modelValue" v-model="form.content.auditorIds" :disabled="saving" @update:model-value="auditorError = ''" />
          </el-form-item>
          <el-form-item label="审批超时（分钟）" required><el-input-number v-model="form.content.timeoutMinutes" :min="1" :max="1440" :precision="0" controls-position="right" /></el-form-item>
        </div>
      </template>
      <el-alert v-if="contentError && !isCommandType(form.ruleType)" :title="contentError" type="error" :closable="false" show-icon />
    </el-form>
    <template #footer><el-button :disabled="saving" @click="emit('update:modelValue', false)">取消</el-button><el-button type="primary" :loading="saving" :disabled="dictionaryLoading" @click="submit">{{ global ? '确定' : '保存' }}</el-button></template>
  </el-dialog>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import RuleAuditorPicker from './RuleAuditorPicker.vue'
import { defaultContent, parseContent, buildContent, isCommandType, isApprovalType, MAX_SPECIAL_CHARS_LENGTH, selectSpecialChar } from './ruleContent'
import { preserveSelected, preferredValue, commandOptions } from './ruleCatalog'

const props = defineProps({ modelValue: Boolean, rule: Object, global: Boolean, saving: Boolean, dictionaries: { type: Object, default: () => ({}) }, dictionaryLoading: Boolean, dictionaryError: String })
const emit = defineEmits(['update:modelValue', 'submit', 'refresh-dictionaries'])
const formRef = ref(), patternInput = ref(''), contentError = ref(''), auditorError = ref('')
const form = reactive({ ruleName: '', ruleType: '', enabled: true, priority: 0, content: {} })
const formRules = { ruleName: [{ required: true, whitespace: true, message: '请输入规则名称', trigger: 'blur' }], ruleType: [{ required: true, message: '请选择规则类型', trigger: 'change' }] }
const title = computed(() => `${props.rule ? '编辑' : '新增'}${props.global ? '全局' : ''}规则`)
const ruleTypes = computed(() => preserveSelected(props.dictionaries.ruleTypes, form.ruleType))
const protocolOptions = computed(() => preserveSelected(props.dictionaries.protocolOptions, form.content.protocols))
const matchOptions = computed(() => preserveSelected(props.dictionaries.matchOptions, form.content.matchMode))
const weekOptions = computed(() => preserveSelected(props.dictionaries.weekOptions, form.content.weekDays))
const dateModeOptions = computed(() => preserveSelected(props.dictionaries.dateModeOptions, form.content.mode))
const zoneOptions = computed(() => {
  const options = [...(props.dictionaries.zoneOptions || [])], zone = form.content.zoneId
  if (zone && !options.some(item => item.value === zone)) options.push({ value: zone, label: zone })
  return options
})
const specialCharOptions = computed(() => props.dictionaries.specialCharOptions || [])
const quickCommands = computed(() => commandOptions(props.dictionaries, form.content.protocols, form.ruleType))
function newContent(type) {
  const content = defaultContent(type), dict = props.dictionaries
  if (isCommandType(type)) {
    content.matchMode = preferredValue(dict.matchOptions, 'contains')
    const protocol = preferredValue(dict.protocolOptions, 'ssh')
    content.protocols = protocol ? [protocol] : []
  }
  if (type === 'DATE') content.mode = preferredValue(dict.dateModeOptions, 'deny')
  if (type === 'CYCLE') content.weekDays = content.weekDays.filter(day => dict.weekOptions?.some(item => item.value === day))
  return content
}
watch(() => props.modelValue, open => {
  if (!open) return
  const type = props.rule?.ruleType ?? (props.global ? preferredValue(props.dictionaries.ruleTypes, 'COMMAND_BLACKLIST') : '')
  try {
    Object.assign(form, { ruleName: props.rule?.ruleName || '', ruleType: type, enabled: props.rule?.enabled ?? true, priority: props.rule?.priority ?? 0, content: props.rule ? parseContent(type, props.rule.ruleContent) : newContent(type) })
  } catch (error) { ElMessage.error(error.message); emit('update:modelValue', false); return }
  patternInput.value = ''; contentError.value = ''; auditorError.value = ''
})
function changeType(type) {
  if (type === form.ruleType) return
  Object.assign(form, { ruleType: type, content: newContent(type) })
  patternInput.value = ''; contentError.value = ''; auditorError.value = ''
}
function addPatterns() {
  const values = patternInput.value.split(/\r?\n/).map(value => value.trim()).filter(Boolean)
  const patterns = [...new Set([...form.content.patterns, ...values])]
  if (patterns.length > 100 || patterns.some(value => value.length > 2048)) { contentError.value = '命令模式最多 100 条，每条最多 2048 个字符'; return false }
  form.content.patterns = patterns; patternInput.value = ''; contentError.value = ''; return true
}
function addQuickPattern(value) { if (!form.content.patterns.includes(value)) { patternInput.value = [patternInput.value, value].filter(Boolean).join('\n'); addPatterns() } }
async function submit() {
  if (props.dictionaryLoading || !await formRef.value.validate().catch(() => false)) return
  if (!props.rule && !props.dictionaries.ruleTypes?.some(item => item.value === form.ruleType)) { contentError.value = '请先配置并启用对应规则类型字典'; return }
  if (!props.rule && isCommandType(form.ruleType) && !props.dictionaries.protocolOptions?.length) { contentError.value = '请先配置并启用命令协议字典'; return }
  if (isCommandType(form.ruleType) && patternInput.value.trim() && !addPatterns()) return
  if (!props.global && isApprovalType(form.ruleType) && !form.content.auditorIds.length) { auditorError.value = '请选择审核人'; return }
  let ruleContent
  try { ruleContent = buildContent(form.ruleType, form.content, props.global); contentError.value = '' }
  catch (error) { contentError.value = error.message; return }
  emit('submit', { ruleName: form.ruleName.trim(), ruleType: form.ruleType, enabled: form.enabled, priority: form.priority, ruleContent })
}
</script>

<style lang="scss">
body .el-dialog.pg-rule-editor {
  max-width: calc(100% - 32px); max-height: calc(100dvh - 32px); display: flex; flex-direction: column; --el-font-size-base: 13px; --el-component-size: 32px;
  .el-dialog__header { padding: 16px 20px; flex-shrink: 0; }
  .el-dialog__title { font-size: 16px; }
  .el-dialog__headerbtn { top: 7px; }
  .el-dialog__body { padding: 18px 20px 4px; overflow-y: auto; min-height: 0; }
  .el-dialog__footer { padding: 12px 20px; flex-shrink: 0; }
  .el-form-item { min-width: 0; margin-bottom: 18px; }
  .el-form-item__label { font-size: 13px; line-height: 20px; margin-bottom: 6px; }
  .el-select, .el-input-number { width: 100%; }
  .el-form-item__content { min-width: 0; }
  .rule-basic-grid { display: grid; grid-template-columns: minmax(0, 2fr) minmax(0, 1fr); gap: 0 20px; }
  .rule-basic-wide { grid-column: 1 / -1; }
  .rule-type-options { max-width: 100%; gap: 8px 0; padding: 1px; }
  .rule-type-options .el-radio-button { max-width: 100%; }
  .rule-type-options .el-radio-button__inner { max-width: 100%; min-height: 32px; padding: 7px 10px; line-height: 16px; white-space: normal; overflow-wrap: anywhere; }
  .rule-type-hint { color: var(--pg-muted); }
  .rule-field-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 20px; }
  .rule-section-title { font-weight: 600; font-size: 13px; border-top: 1px solid var(--pg-border); padding: 14px 0; color: var(--pg-text); }
  .rule-pattern-editor, .rule-ranges { width: 100%; min-width: 0; }
  .rule-pattern-input { display: flex; gap: 10px; align-items: flex-start; }
  .rule-pattern-input .el-textarea { flex: 1; min-width: 0; }
  .rule-pattern-tags { display: flex; flex-wrap: wrap; align-items: flex-start; gap: 8px; padding: 10px 0 0; max-height: 136px; overflow-y: auto; }
  .rule-pattern-tags .el-tag { max-width: 100%; height: auto; min-height: 24px; padding-top: 3px; padding-bottom: 3px; }
  .rule-pattern-tags .el-tag__content { white-space: pre-wrap; overflow-wrap: anywhere; }
  .rule-quick-commands { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin-top: 10px; }
  .rule-quick-commands > span { color: var(--pg-muted); font-size: 12px; margin-right: 2px; }
  .rule-quick-commands .el-button { margin-left: 0; }
  .rule-special-chars { width: 100%; display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin-top: 8px; }
  .rule-special-chars > span { color: var(--pg-muted); font-size: 12px; }
  .rule-special-chars .el-checkbox { margin: 0; }
  .rule-range-row { display: flex; gap: 8px; align-items: center; margin-bottom: 10px; }
  .rule-range-row .el-date-editor { flex: 1; width: 0; min-width: 0; }
  .rule-weekdays { display: flex; flex-wrap: wrap; gap: 8px; }
  .rule-weekdays .el-checkbox { margin: 0; }
  .el-alert { margin-bottom: 16px; }
  @media (max-width: 600px) {
    .rule-basic-grid, .rule-field-grid { grid-template-columns: minmax(0, 1fr); }
    .rule-type-options { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; width: 100%; align-items: stretch; }
    .rule-type-options .el-radio-button__inner { display: flex; align-items: center; justify-content: center; height: 100%; border-radius: var(--el-border-radius-base); }
  }
}
</style>
