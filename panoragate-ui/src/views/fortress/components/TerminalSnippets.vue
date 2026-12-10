<template>
  <section class="terminal-snippets" aria-label="命令片段">
    <header>
      <AInput v-model="query" allow-clear aria-label="搜索命令片段" placeholder="搜索名称、分组或命令" />
      <AButton size="small" type="text" title="新建片段" aria-label="新建" :disabled="!loaded || writing" @click="edit()"><IconPlus /></AButton>
      <AButton size="small" type="text" title="刷新命令片段" aria-label="刷新命令片段" :loading="loading" :disabled="writing" @click="load"><IconRefresh /></AButton>
    </header>
    <form v-if="draft" class="snippet-form" @submit.prevent="save">
      <AInput v-model="draft.name" aria-label="片段名称" placeholder="片段名称" :max-length="80" />
      <AInput v-model="draft.group" aria-label="片段分组" placeholder="分组（可选）" :max-length="80" />
      <ATextarea v-model="draft.command" aria-label="片段命令" placeholder="命令内容（不要保存密码或密钥）" :max-length="8192" :auto-size="{ minRows: 3, maxRows: 8 }" />
      <div class="snippet-actions">
        <AButton size="small" type="primary" html-type="submit" :loading="writing" :disabled="!draft.name.trim() || !draft.command.trim()">保存</AButton>
        <AButton size="small" :disabled="writing" @click="draft = null">取消</AButton>
      </div>
    </form>
    <ACollapse v-if="Object.keys(grouped).length" v-model:active-key="expanded" :bordered="false">
      <ACollapseItem v-for="(items, group) in grouped" :key="group" :header="group">
        <article v-for="item in items" :key="item.id" class="snippet-item">
          <strong>{{ item.name }}</strong>
          <pre>{{ item.command }}</pre>
          <div class="snippet-actions">
            <AButton size="mini" :disabled="!connected" @click="$emit('paste', item.command)">粘贴</AButton>
            <AButton size="mini" :disabled="!connected" @click="$emit('execute', item.command)">执行</AButton>
            <AButton size="mini" @click="copy(item.command)">复制</AButton>
            <AButton size="mini" :disabled="writing" @click="edit(item)">编辑</AButton>
            <APopconfirm content="删除此命令片段？" popup-container=".host-terminal" @ok="remove(item.id)"><AButton size="mini" status="danger" :disabled="writing">删除</AButton></APopconfirm>
          </div>
        </article>
      </ACollapseItem>
    </ACollapse>
    <AEmpty v-if="!Object.keys(grouped).length" :description="loading ? '正在读取命令片段…' : loaded ? '没有匹配的命令片段' : '命令片段读取失败'" />
    <AButton v-if="!loading && !loaded" size="small" @click="load">重试</AButton>
    <p v-if="!connected">连接 SSH 后可向当前会话粘贴或执行。</p>
    <p role="status">{{ status }}</p>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { Button as AButton, Collapse as ACollapse, CollapseItem as ACollapseItem, Empty as AEmpty,
  Input as AInput, Popconfirm as APopconfirm, Textarea as ATextarea } from '@arco-design/web-vue'
import { IconPlus, IconRefresh } from '@arco-design/web-vue/es/icon'
import '@arco-design/web-vue/es/collapse/style/index.css'
import '@arco-design/web-vue/es/popconfirm/style/index.css'
import { deleteSnippet, loadSnippets, saveSnippet } from '@/api/fortress/hostTerminal'

defineProps({ connected: Boolean })
defineEmits(['paste', 'execute'])
const snippets = ref([]), loaded = ref(false), loading = ref(false), writing = ref(false)
const query = ref(''), draft = ref(null), status = ref('')
const groupName = item => item.group || '未分组'
const expanded = ref([])
const grouped = computed(() => {
  const term = query.value.trim().toLowerCase()
  const result = Object.create(null)
  for (const item of snippets.value) {
    if (![item.name, item.group, item.command].some(value => value.toLowerCase().includes(term))) continue
    (result[groupName(item)] ??= []).push(item)
  }
  return result
})

function edit(item) { draft.value = item ? { ...item } : { name: '', group: '', command: '' }; status.value = '' }
async function load() {
  if (loading.value) return
  loading.value = true
  try {
    snippets.value = (await loadSnippets()).data
    expanded.value = [...new Set(snippets.value.map(groupName))]
    loaded.value = true
  } catch { loaded.value = false }
  finally { loading.value = false }
}
async function save() {
  if (writing.value) return
  const { id, name, group, command } = draft.value
  if (!name.trim() || !command.trim()) return
  writing.value = true
  status.value = ''
  try {
    const { data: entry } = await saveSnippet(id, { name: name.trim(), group: group.trim(), command })
    snippets.value = [entry, ...snippets.value.filter(item => item.id !== entry.id)]
    if (!expanded.value.includes(groupName(entry))) expanded.value.push(groupName(entry))
    draft.value = null
  } catch { status.value = '命令片段未保存，请重试。' }
  finally { writing.value = false }
}
async function remove(id) {
  if (writing.value) return
  writing.value = true
  status.value = ''
  try {
    await deleteSnippet(id)
    snippets.value = snippets.value.filter(item => item.id !== id)
    if (draft.value?.id === id) draft.value = null
  } catch { status.value = '命令片段未删除，请重试。' }
  finally { writing.value = false }
}
async function copy(text) {
  try { await navigator.clipboard.writeText(text); status.value = '已复制' }
  catch { status.value = '无法访问剪贴板，请选中命令手动复制' }
}
onMounted(load)
</script>

<style scoped>
.terminal-snippets { min-width: 0; }
header, .snippet-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 5px; }
header { flex-wrap: nowrap; margin-bottom: 12px; }
header > :deep(.arco-input-wrapper) { flex: 1; min-width: 0; }
.snippet-form, .snippet-item { display: grid; gap: 8px; padding-bottom: 10px; }
.snippet-item + .snippet-item { border-top: 1px solid var(--color-border); padding-top: 10px; }
pre { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
p { font-size: 12px; color: var(--color-text-3); }
</style>
