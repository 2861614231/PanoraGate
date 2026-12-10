<template>
  <div ref="content" class="pg-list-viewport" :style="{ height: height ? `${height}px` : undefined }"><slot /></div>
</template>
<script setup>
import { ref } from 'vue'
import { useListHeight } from '../useListHeight'
const content = ref()
const height = useListHeight(content)
</script>
<style scoped>
.pg-list-viewport { overflow: auto; min-width: 0; }
.pg-list-viewport > :deep(.el-empty) { min-height: 100%; }
</style>
