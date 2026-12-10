<template>
  <div class="accounts-row-actions">
    <el-button link type="primary" :aria-label="`编辑 ${account}`" @click="$emit('edit')">编辑</el-button>
    <el-dropdown trigger="click" @command="$emit('remove')">
      <el-button link type="primary" :aria-label="`${account} 的更多操作`">更多<el-icon><ArrowDown /></el-icon></el-button>
      <template #dropdown><el-dropdown-menu><el-dropdown-item command="delete">删除账号</el-dropdown-item></el-dropdown-menu></template>
    </el-dropdown>
  </div>
</template>
<script setup>
defineProps({ account: { type: String, required: true } })
defineEmits(['edit', 'remove'])
</script>
<style scoped>
.accounts-row-actions { display: flex; align-items: center; gap: 8px; }
.accounts-row-actions .el-button { margin-left: 0; }
.accounts-row-actions .el-icon { margin-left: 3px; }
</style>
