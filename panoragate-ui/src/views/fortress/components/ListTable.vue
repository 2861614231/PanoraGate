<template>
  <el-table ref="table" v-bind="$attrs" :height="height" class="pg-list-table">
    <template v-for="(_, name) in $slots" #[name]="scope"><slot :name="name" v-bind="scope || {}" /></template>
  </el-table>
</template>
<script setup>
import { ref } from 'vue'
import { useListHeight } from '../useListHeight'
defineOptions({ inheritAttrs: false })
const table = ref()
const height = useListHeight(table)
defineExpose({
  clearSelection: () => table.value?.clearSelection(),
  sort: (prop, order) => table.value?.sort(prop, order)
})
</script>
