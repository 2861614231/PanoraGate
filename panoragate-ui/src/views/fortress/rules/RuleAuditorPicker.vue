<template>
  <div class="rule-auditor-field">
    <el-button icon="Plus" :disabled="disabled" @click="open">选择审核人</el-button>
    <span class="pg-secondary">{{ modelValue.length ? `已选 ${modelValue.length} 人` : '暂未选择' }}</span>
    <div v-if="modelValue.length" class="rule-auditor-summary">
      <el-tag v-for="id in modelValue.slice(0, 3)" :key="id" type="info" effect="plain" size="small" :title="label(id, known.get(id))">{{ label(id, known.get(id)) }}</el-tag>
      <span v-if="modelValue.length > 3" class="pg-secondary">另有 {{ modelValue.length - 3 }} 人</span>
    </div>
  </div>
  <el-dialog v-model="visible" title="选择审核人" class="pg-auditor-dialog" width="min(760px, 94vw)" append-to-body align-center destroy-on-close :close-on-click-modal="false" @close="stopLoading">
    <div class="rule-auditor-layout">
      <section class="rule-auditor-candidates" aria-label="候选审核人">
        <el-input v-model="keyword" clearable maxlength="100" prefix-icon="Search" placeholder="搜索姓名或用户名" aria-label="搜索姓名或用户名" @keyup.enter="searchNow" />
        <div class="rule-auditor-list" v-loading="loading">
          <div v-if="loadFailed" class="rule-auditor-empty" role="alert">审核人加载失败 <el-button link type="primary" @click="loadPage">重试</el-button></div>
          <div v-else-if="!items.length && !loading" class="rule-auditor-empty" role="status">{{ keyword.trim() ? '没有匹配的审核人' : '暂无可选审核人' }}</div>
          <template v-else-if="items.length">
            <div class="rule-auditor-table-head">
              <el-checkbox :model-value="wholePageSelected" :indeterminate="somePageSelected && !wholePageSelected" aria-label="全选本页审核人" @change="setPageSelection">全选本页</el-checkbox>
              <span class="pg-secondary">共 {{ total }} 人</span>
            </div>
            <ul class="rule-auditor-rows">
              <li v-for="user in items" :key="user.userId">
                <el-checkbox :model-value="draft.has(user.userId)" @change="checked => toggle(user, checked)">
                  <span class="rule-auditor-name" :title="label(user.userId, user)">{{ label(user.userId, user) }}</span>
                  <span v-if="user.nickName && user.nickName !== user.userName" class="pg-secondary" :title="user.userName">{{ user.userName }}</span>
                </el-checkbox>
              </li>
            </ul>
          </template>
        </div>
        <nav v-if="pageCount > 1" class="rule-auditor-pages" aria-label="审核人分页">
          <el-button size="small" :disabled="page <= 1 || loading" @click="goToPage(page - 1)">上一页</el-button>
          <span class="pg-secondary" aria-live="polite">{{ page }} / {{ pageCount }}</span>
          <el-button size="small" :disabled="page >= pageCount || loading" @click="goToPage(page + 1)">下一页</el-button>
        </nav>
      </section>
      <section class="rule-auditor-selected" aria-label="已选审核人">
        <div class="rule-auditor-selected-head"><strong>已选 {{ draft.size }} 人</strong><el-button v-if="draft.size" link @click="draft = new Map()">清空</el-button></div>
        <div v-if="!draft.size" class="rule-auditor-empty">尚未选择审核人</div>
        <ul v-else class="rule-auditor-selected-rows">
          <li v-for="[id, user] in draft" :key="id">
            <div><span :title="label(id, user)">{{ label(id, user) }}</span><small v-if="user?.nickName && user.nickName !== user.userName" class="pg-secondary">{{ user.userName }}</small></div>
            <el-button link icon="Close" :aria-label="`移除 ${label(id, user)}`" @click="toggle({ userId: id }, false)" />
          </li>
        </ul>
      </section>
    </div>
    <template #footer><el-button @click="visible = false">取消</el-button><el-button type="primary" @click="confirm">确认选择</el-button></template>
  </el-dialog>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { auditorCandidates, ruleAuditorsById } from '@/api/fortress'
import { auditorLabel as label, changeAuditorSelection, seedAuditorSelection } from './auditorSelection.js'

const props = defineProps({ modelValue: { type: Array, default: () => [] }, disabled: Boolean })
const emit = defineEmits(['update:modelValue'])
const known = shallowRef(new Map()), draft = shallowRef(new Map())
const visible = ref(false), keyword = ref(''), page = ref(1), total = ref(0)
const items = ref([]), loading = ref(false), loadFailed = ref(false)
const pageSize = 20
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const wholePageSelected = computed(() => items.value.length > 0 && items.value.every(user => draft.value.has(user.userId)))
const somePageSelected = computed(() => items.value.some(user => draft.value.has(user.userId)))
let pageRequest = 0, labelRequest = 0, timer

async function loadNames(ids) {
  const request = ++labelRequest
  const unknown = [...new Set(ids)].filter(id => Number.isSafeInteger(id) && id > 0 && !known.value.has(id))
  if (!unknown.length) return
  try {
    const chunks = Array.from({ length: Math.ceil(unknown.length / 100) }, (_, index) => unknown.slice(index * 100, (index + 1) * 100))
    const results = await Promise.all(chunks.map(ruleAuditorsById))
    if (request !== labelRequest) return
    const users = results.flatMap(response => response.data || [])
    known.value = new Map([...known.value, ...users.map(user => [user.userId, user])])
    if (visible.value) draft.value = changeAuditorSelection(draft.value, users.filter(user => draft.value.has(user.userId)), true)
  } catch {}
}

async function loadPage() {
  clearTimeout(timer)
  const request = ++pageRequest
  loading.value = true
  loadFailed.value = false
  try {
    const { data } = await auditorCandidates({ keyword: keyword.value.trim(), pageNum: page.value, pageSize })
    if (request !== pageRequest || !visible.value) return
    total.value = data.total
    if (page.value > pageCount.value) { goToPage(pageCount.value); return }
    items.value = data.items || []
  } catch {
    if (request === pageRequest && visible.value) { items.value = []; loadFailed.value = true }
  } finally {
    if (request === pageRequest) loading.value = false
  }
}
function goToPage(next) { page.value = next; items.value = []; void loadPage() }
function searchNow() { goToPage(1) }
function toggle(user, selected) { draft.value = changeAuditorSelection(draft.value, [user], selected === true) }
function setPageSelection(selected) { draft.value = changeAuditorSelection(draft.value, items.value, selected === true) }
function open() {
  draft.value = seedAuditorSelection(props.modelValue, known.value)
  keyword.value = ''; page.value = 1; total.value = 0; items.value = []
  visible.value = true
  void loadPage()
}
function confirm() {
  const selected = [...draft.value.keys()]
  known.value = new Map([...draft.value].filter(([, user]) => !!user))
  emit('update:modelValue', selected)
  visible.value = false
}
function stopLoading() { ++pageRequest; clearTimeout(timer); loading.value = false }
watch(() => props.modelValue, loadNames, { immediate: true })
watch(keyword, () => {
  if (!visible.value) return
  stopLoading(); page.value = 1; total.value = 0; items.value = []; loadFailed.value = false; loading.value = true
  timer = setTimeout(searchNow, 250)
}, { flush: 'sync' })
onBeforeUnmount(() => { stopLoading(); ++labelRequest })
</script>

<style>
body .el-dialog.pg-auditor-dialog .el-dialog__body { max-height: min(69dvh, 590px); overflow-y: auto; }
</style>
<style scoped>
.rule-auditor-field, .rule-auditor-summary { display: flex; align-items: center; flex-wrap: wrap; gap: 5px 8px; min-width: 0; }
.rule-auditor-summary { width: 100%; }
.rule-auditor-summary .el-tag { max-width: 105px; }
.rule-auditor-summary .el-tag :deep(.el-tag__content) { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.rule-auditor-layout { display: grid; grid-template-columns: minmax(0, 3fr) minmax(0, 2fr); gap: 18px; }
.rule-auditor-candidates, .rule-auditor-selected { min-width: 0; }
.rule-auditor-selected { border: 1px solid var(--pg-border); border-radius: 8px; background: var(--pg-subtle); align-self: start; }
.rule-auditor-list { min-height: 108px; border: 1px solid var(--pg-border); border-radius: 8px; margin-top: 8px; }
.rule-auditor-table-head, .rule-auditor-pages, .rule-auditor-selected-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 6px 10px; }
.rule-auditor-table-head, .rule-auditor-selected-head { border-bottom: 1px solid var(--pg-border); }
.rule-auditor-pages { padding: 8px 0 0; }
.rule-auditor-pages .el-button { margin: 0; }
.rule-auditor-empty { color: var(--pg-muted); padding: 14px 10px; }
.rule-auditor-rows, .rule-auditor-selected-rows { max-height: min(38dvh, 300px); overflow-y: auto; margin: 0; padding: 0; list-style: none; }
.rule-auditor-rows li + li, .rule-auditor-selected-rows li + li { border-top: 1px solid var(--pg-border); }
.rule-auditor-rows .el-checkbox { box-sizing: border-box; width: 100%; height: auto; min-height: 38px; padding: 4px 10px; margin: 0; font-weight: 400; }
.rule-auditor-rows .el-checkbox :deep(.el-checkbox__label) { min-width: 0; display: flex; align-items: center; gap: 10px; }
.rule-auditor-name, .rule-auditor-rows .pg-secondary, .rule-auditor-selected-rows li div > * { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rule-auditor-selected-rows li { display: flex; justify-content: space-between; align-items: center; gap: 8px; padding: 6px 10px; }
.rule-auditor-selected-rows li div { display: grid; min-width: 0; }
@media (max-width: 580px) { .rule-auditor-layout { grid-template-columns: minmax(0, 1fr); } .rule-auditor-selected-rows { max-height: 140px; } }
</style>
