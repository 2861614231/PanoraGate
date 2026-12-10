<template><span class="pg-protocol" :class="`pg-protocol--${kind}`"><span class="pg-protocol-dot" />{{ protocol?.toUpperCase() || '未知' }}</span></template>
<script setup>
const props = defineProps({ protocol: { type: String, default: '' } })
const kind = computed(() => ['ssh', 'rdp', 'vnc', 'mysql', 'postgresql', 'redis'].includes(props.protocol?.toLowerCase()) ? props.protocol.toLowerCase() : 'other')
</script>
<style scoped>
.pg-protocol{--protocol-color:#66758e;display:inline-flex;align-items:center;gap:6px;padding:1px 9px;line-height:20px;border-radius:4px;font-size:11px;font-weight:550;white-space:nowrap;color:var(--protocol-color);background:color-mix(in srgb,var(--protocol-color) 9%,var(--pg-surface));font-family:inherit}
.pg-protocol-dot{width:5px;height:5px;background:currentColor;border-radius:50%;flex-shrink:0}
.pg-protocol--ssh{--protocol-color:#2463eb}.pg-protocol--rdp{--protocol-color:#8054d7}.pg-protocol--vnc{--protocol-color:#bc5ca8}.pg-protocol--mysql{--protocol-color:#178aa8}.pg-protocol--postgresql{--protocol-color:#536ec9}.pg-protocol--redis{--protocol-color:#da5866}
:global(html.dark) .pg-protocol--ssh{--protocol-color:#8cb4ff}
:global(html.dark) .pg-protocol--rdp{--protocol-color:#bb9aef}
:global(html.dark) .pg-protocol--vnc{--protocol-color:#d894c8}
:global(html.dark) .pg-protocol--mysql{--protocol-color:#59bbd3}
:global(html.dark) .pg-protocol--postgresql{--protocol-color:#9baff4}
:global(html.dark) .pg-protocol--redis{--protocol-color:#ef919c}
</style>
