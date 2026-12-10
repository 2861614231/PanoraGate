<template>
  <el-select :model-value="modelValue" @update:model-value="$emit('update:modelValue', $event)" aria-label="协议筛选" placeholder="全部协议" style="width: 160px">
    <el-option label="全部协议" value="" />
    <el-option v-for="item in available" :key="item.value" :label="item.label" :value="item.value" />
  </el-select>
</template>
<script setup>
import { checkPermi } from '@/utils/permission'
const props = defineProps({ modelValue: { type: String, default: '' }, purpose: { type: String, default: 'audit' } })
defineEmits(['update:modelValue'])
const protocols = [{ value: 'ssh', label: 'SSH', source: 'ssh' }, { value: 'mysql', label: 'MySQL', source: 'database' }, { value: 'postgresql', label: 'PostgreSQL', source: 'database' }, { value: 'redis', label: 'Redis', source: 'database' }, { value: 'rdp', label: 'RDP', source: 'desktop' }, { value: 'vnc', label: 'VNC', source: 'desktop' }]
const available = computed(() => protocols.filter(item => checkPermi([`fortress:${item.source}:${props.purpose}`]) || props.purpose === 'audit' && checkPermi(['fortress:target:list'])))
</script>
