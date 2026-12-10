<template>
  <header class="pg-page-header">
    <div class="pg-page-heading"><span class="pg-page-eyebrow">{{ section }}</span><h1>{{ title }}</h1><p class="pg-page-description">{{ description }}</p></div>
    <div v-if="$slots.default" class="pg-page-header-actions"><slot /></div>
  </header>
</template>
<script setup>
defineProps({ title: { type: String, required: true }, description: { type: String, default: '' }, section: { type: String, default: '全景御维' } })
</script>
