<template>
  <div class="pg-pagination">
    <el-pagination size="small" v-model:current-page="current" v-model:page-size="size" :total="total" :page-sizes="[10, 20, 50, 100]" :pager-count="5" layout="total, sizes, prev, pager, next, jumper" background />
  </div>
</template>
<script setup>
const props = defineProps({ page: { type: Number, default: 1 }, pageSize: { type: Number, default: 20 }, total: { type: Number, required: true } })
const emit = defineEmits(['update:page', 'update:pageSize'])
const current = computed({ get: () => props.page, set: value => emit('update:page', value) })
const size = computed({ get: () => props.pageSize, set: value => emit('update:pageSize', value) })
</script>
