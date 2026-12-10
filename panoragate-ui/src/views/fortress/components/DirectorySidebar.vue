<template>
  <aside class="pg-directory-sidebar" :aria-labelledby="headingId">
    <header class="directory-header">
      <h2 :id="headingId">{{ title }}</h2>
      <div>
        <el-button v-if="canEdit" text icon="Plus" :title="`新增${title}`" :aria-label="`新增${title}`" @click="$emit('add')" />
        <el-button text icon="Refresh" :title="`刷新${title}`" :aria-label="`刷新${title}`" :loading="loading" @click="$emit('refresh')" />
      </div>
    </header>
    <div class="directory-search">
      <el-input v-model="keyword" clearable prefix-icon="Search" :placeholder="`搜索${title}`" :aria-label="`搜索${title}`" />
    </div>
    <nav v-loading="loading" class="directory-list" :aria-label="`${title}列表`">
      <div v-for="item in visibleItems" :key="item[itemKey]" class="directory-item" :class="{ 'is-active': item[itemKey] === selectedId }">
        <button type="button" class="directory-select" :aria-pressed="item[itemKey] === selectedId" @click="$emit('select', item)">
          <el-icon aria-hidden="true"><slot name="icon" /></el-icon>
          <span class="directory-name" :title="item[labelKey]">{{ item[labelKey] }}</span>
          <slot name="meta" :item="item" />
        </button>
        <el-dropdown v-if="canEdit" class="directory-actions" trigger="click" @command="action => $emit('action', action, item)">
          <el-button text icon="MoreFilled" :aria-label="`${title}操作：${item[labelKey]}`" :title="`${title}操作`" />
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="edit">编辑{{ title }}</el-dropdown-item>
              <el-dropdown-item command="delete" divided>删除{{ title }}</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
      <p v-if="!loading && (failed || !visibleItems.length)" class="directory-empty" role="status">{{ emptyText }}</p>
    </nav>
  </aside>
</template>

<script setup>
import { computed, useId } from 'vue'

const props = defineProps({
  title: { type: String, required: true },
  items: { type: Array, required: true },
  itemKey: { type: String, default: 'id' },
  labelKey: { type: String, required: true },
  selectedId: [String, Number],
  loading: Boolean,
  failed: Boolean,
  canEdit: Boolean
})
const keyword = defineModel('keyword', { type: String, required: true })
defineEmits(['add', 'refresh', 'select', 'action'])
const headingId = `directory-${useId()}`
const search = computed(() => keyword.value.trim().toLowerCase())
const visibleItems = computed(() => props.items.filter(item => String(item[props.labelKey] ?? '').toLowerCase().includes(search.value)))
const emptyText = computed(() => props.failed ? `${props.title}加载失败，请刷新重试` : search.value ? `没有匹配的${props.title}` : `暂无${props.title}`)
</script>

<style scoped>
.pg-directory-sidebar { min-width: 0; margin: 0; padding: 0; border: 1px solid var(--pg-border); border-radius: 6px; background: var(--pg-surface); line-height: normal; }
.directory-header { display: flex; justify-content: space-between; align-items: center; padding: 0 8px 0 14px; min-height: 44px; border-bottom: 1px solid var(--pg-border); }
.directory-header h2 { margin: 0; font-size: 15px; color: var(--pg-text); }
.directory-header .el-button { margin: 0; padding: 6px; }
.directory-search { padding: 10px 8px 4px; }
.directory-list { padding: 4px 8px 8px; max-height: min(65vh, 640px); overflow: auto; }
.directory-item { display: flex; align-items: center; border-radius: 4px; color: var(--pg-text); }
.directory-item + .directory-item { margin-top: 2px; }
.directory-item:hover { background: var(--pg-hover); }
.directory-item.is-active { background: var(--pg-accent-soft); color: var(--el-color-primary); font-weight: 600; }
.directory-select { display: flex; flex: 1; align-items: center; gap: 8px; min-width: 0; border: 0; border-radius: inherit; padding: 8px; text-align: left; font: inherit; color: inherit; background: transparent; cursor: pointer; }
.directory-select:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: -2px; }
.directory-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.directory-select .el-icon, .directory-select :slotted(small), .directory-actions { flex-shrink: 0; }
.directory-select :slotted(small), .directory-empty { color: var(--pg-muted); }
.directory-actions { margin-right: 4px; }
.directory-actions .el-button { width: 28px; height: 28px; padding: 0; }
.directory-empty { padding: 4px 6px; font-size: 12px; }
@media (max-width: 880px) { .directory-list { max-height: 148px; } }
</style>
