<template>
  <div class="sidebar-logo-container" :class="{ collapse }">
    <router-link class="sidebar-logo-link" to="/" aria-label="全景御维首页">
      <img :src="logo" class="sidebar-logo" alt="" />
      <span v-if="!collapse" class="pg-brand-copy"><strong>全景御维</strong><small>PanoraGate</small></span>
    </router-link>
  </div>
</template>
<script setup>
import logo from '@/assets/logo/panoragate.svg'
defineProps({ collapse: { type: Boolean, required: true } })
</script>
<style scoped lang="scss">
.sidebar-logo-container { height: var(--pg-navbar-height); border-bottom: 1px solid var(--pg-border); padding: 0 22px; overflow: hidden; }
.sidebar-logo-link { display: flex !important; align-items: center; gap: 11px; height: var(--pg-navbar-height); white-space: nowrap; }
.sidebar-logo { width: 30px; height: 34px; flex-shrink: 0; }
.pg-brand-copy { display: flex; flex-direction: column; gap: 2px; }
.pg-brand-copy strong { color: var(--pg-text); font-size: 16px; line-height: 20px; font-weight: 650; letter-spacing: 1px; display: flex; align-items: center; gap: 9px; }
.pg-brand-copy small { color: var(--pg-muted); font-size: 10px; line-height: 12px; letter-spacing: 1.7px; }
.pg-brand-mark { color: var(--el-color-primary); font-size: 10px; border: 1px solid var(--pg-border); border-radius: 4px; padding: 2px 4px; letter-spacing: 0; }
.collapse { padding: 0 10px; }
.collapse .sidebar-logo { width: 30px; }
:global(.theme-dark .pg-brand-copy strong) { color: #e3eaf5; }
:global(.theme-dark .pg-brand-copy small) { color: #9aa9bf; }
</style>
