<template>
  <SshConsole v-if="family === 'ssh'" :ref="register" :connection="connection" :address="address"
    :preferences="preferences" :active="active" :label-actions="labelActions"
    @credentials-sent="$emit('credentials-sent')" @shortcut="$emit('shortcut', $event)" />
  <div v-else-if="family === 'desktop'" class="asset-client desktop-client">
    <DesktopConsole :connection="connection" :active="active" @credentials-sent="$emit('credentials-sent')" />
  </div>
  <DatabaseConsole v-else-if="family === 'database'" :connection="connection" :address="address"
    :preferences="preferences" :active="active" :label-actions="labelActions"
    @credentials-sent="$emit('credentials-sent')" @shortcut="$emit('shortcut', $event)" />
</template>

<script setup>
import { computed } from 'vue'
import SshConsole from './SshConsole.vue'
import DesktopConsole from './DesktopConsole.vue'
import DatabaseConsole from './DatabaseConsole.vue'
import { connectionFamily } from '../targets/connectionProtocol.js'

const props = defineProps({ connection: { type: Object, required: true }, address: String,
  preferences: { type: Object, required: true }, active: Boolean, labelActions: Boolean, register: Function })
defineEmits(['credentials-sent', 'shortcut'])
const family = computed(() => connectionFamily(props.connection.protocol))
</script>

<style scoped>
.asset-client { flex: 1; min-height: 0; min-width: 0; overflow: auto; padding: 12px; background: var(--pg-surface); color: var(--pg-text); }
.desktop-client { --desktop-console-height: 100%; display: grid; grid-template-rows: minmax(0, 1fr); overflow: hidden; }
</style>
