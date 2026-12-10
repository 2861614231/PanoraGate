<template>
  <section class="terminal-settings" :aria-label="labels[panel]">
    <div class="settings-content">
    <div class="settings-heading">
      <h1>{{ labels[panel] }}</h1>
      <span v-if="saving" role="status">正在保存…</span>
      <AButton size="small" type="text" @click="reset">恢复默认</AButton>
      <AButton size="small" type="text" @click="$emit('close')">关闭</AButton>
    </div>
    <template v-if="panel === 'terminal'">
      <h2>SSH 交互设置</h2>
      <div class="settings-grid">
      <label class="settings-field">滚动缓冲区行数
        <AInputNumber v-model="preferences.scrollback" :min="0" :max="10000" :precision="0" size="small" />
      </label>
      <label v-for="(label, key) in interactionSwitches" :key="key" class="settings-field">
        {{ label }} <ASwitch v-model="preferences[key]" size="small" :aria-label="label" />
      </label>
      </div>
    </template>
    <template v-else-if="panel === 'theme'">
      <h2>SSH 主题预览</h2>
      <div class="theme-grid">
      <AButton v-for="(theme, id) in themes" :key="id" class="theme-sample" :aria-pressed="id === preferences.theme"
        :style="{ color: theme.foreground, background: theme.background }" @click="preferences.theme = id">
        <b>{{ theme.label }}<IconCheck v-if="id === preferences.theme" /></b>
        <span class="theme-preview" aria-hidden="true">
          <span :style="{ color: theme.cyan || previewColors.cyan }">operator@panoragate:~$</span> ls -l<br />
          drwxr-xr-x&nbsp; 2 operator operator <span :style="{ color: theme.blue || previewColors.blue }">bin</span><br />
          drwxr-xr-x&nbsp; 4 operator operator <span :style="{ color: theme.blue || previewColors.blue }">logs</span><br />
          lrwxrwxrwx&nbsp; 1 operator operator <span :style="{ color: theme.green || previewColors.green }">tmp</span> → /var/tmp
        </span>
      </AButton>
      </div>
    </template>
    <template v-else-if="panel === 'display'">
      <h2>SSH 显示偏好</h2>
      <div class="settings-grid">
      <label v-for="(field, key) in selectFields" :key="key" class="settings-field">{{ field.label }}
        <ASelect v-model="preferences[key]" :options="field.options" :aria-label="field.label" popup-container=".host-terminal" size="small" />
      </label>
      <label v-for="(field, key) in numberFields" :key="key" class="settings-field">{{ field.label }}
        <AInputNumber v-model="preferences[key]" :min="field.min" :max="field.max" :step="field.step" size="small" />
      </label>
      <label class="settings-field">光标闪烁 <ASwitch v-model="preferences.cursorBlink" size="small" aria-label="光标闪烁" /></label>
      </div>
      <h2>SSH 操作栏</h2>
      <div class="settings-grid">
      <label class="settings-field">显示连接状态 <ASwitch v-model="preferences.showStatus" size="small" aria-label="显示连接状态" /></label>
      <label class="settings-field">终端工具栏
        <ASelect v-model="preferences.toolbarActions" multiple :options="toolbarOptions" aria-label="终端工具栏" popup-container=".host-terminal" size="small" />
      </label>
      </div>
    </template>
    <template v-else>
      <h2>快捷键配置</h2>
      <label class="settings-field keys-switch">启用快捷键 <ASwitch v-model="preferences.shortcutsEnabled" size="small" aria-label="启用快捷键" /></label>
      <div class="settings-grid">
        <label v-for="(label, action) in shortcutActions" :key="action" class="settings-field">{{ label }}
          <AInput :model-value="preferences.shortcuts[action]" readonly :input-attrs="{ 'aria-label': label + '快捷键' }" size="small"
            placeholder="聚焦后按下新组合键" @keydown="record(action, $event)" />
        </label>
      </div>
      <p role="status">{{ shortcutStatus || '录入 Ctrl / Meta + Shift + 字母，按退格或 Delete 清除。Ctrl+C 等终端控制键仍发往远端。' }}</p>
    </template>
    </div>
  </section>
</template>

<script setup>
import { ref, watch } from 'vue'
import { Button as AButton, Input as AInput, InputNumber as AInputNumber, Select as ASelect, Switch as ASwitch } from '@arco-design/web-vue'
import { IconCheck } from '@arco-design/web-vue/es/icon'
import '@arco-design/web-vue/es/select/style/index.css'
import { defaults, preferenceItems, shortcutActions, shortcutFromEvent, themes } from './hostTerminalState.js'

const props = defineProps({ panel: { type: String, required: true }, preferences: { type: Object, required: true }, saving: Boolean })
defineEmits(['close'])

const labels = { terminal: '终端设置', theme: '主题设置', keys: '快捷键设置', display: '显示设置' }
const interactionSwitches = { fastScroll: 'Alt + 滚轮快速滚动', altClickMovesCursor: 'Alt + 点击移动光标', rightClickSelectsWord: '右键选中词条', selectionChangeCopy: '选中自动复制', copyAutoTrim: '复制去除尾部空格', enableUnicode: 'Unicode 11 字宽' }
const previewColors = { red: '#cd3131', green: '#0dbc79', yellow: '#e5e510', blue: '#2472c8', magenta: '#bc3fbc', cyan: '#11a8cd' }
const weights = [{ value: 'normal', label: '常规' }, { value: 'bold', label: '加粗' }, ...['300', '500', '600', '700'].map(value => ({ value, label: value }))]
const selectFields = {
  fontFamily: { label: '字体', options: ['monospace', 'Consolas, monospace', 'Menlo, monospace', '"Courier New", monospace'] },
  fontWeight: { label: '普通字重', options: weights },
  fontWeightBold: { label: '加粗字重', options: weights },
  cursorStyle: { label: '光标样式', options: [{ value: 'block', label: '方块' }, { value: 'bar', label: '竖线' }, { value: 'underline', label: '下划线' }] }
}
const numberFields = { fontSize: { label: '字号', min: 10, max: 36, step: 1 }, lineHeight: { label: '行高', min: 1, max: 2, step: 0.1 }, letterSpacing: { label: '字间距', min: 0, max: 5, step: 1 } }
const toolbarOptions = [{ value: 'search', label: '搜索输出' }, { value: 'disconnect', label: '断开连接' }]
const shortcutStatus = ref('')
watch(() => props.panel, () => { shortcutStatus.value = '' })

function record(action, event) {
  if (event.key === 'Tab' || event.key === 'Escape') return
  event.preventDefault()
  if (event.key === 'Delete' || event.key === 'Backspace') return clear(action)
  const shortcut = shortcutFromEvent(event)
  if (!shortcut) return
  const duplicate = Object.keys(shortcutActions).find(key => key !== action && props.preferences.shortcuts[key] === shortcut)
  if (duplicate) { shortcutStatus.value = `${shortcut} 已分配给「${shortcutActions[duplicate]}」`; return }
  props.preferences.shortcuts[action] = shortcut
  shortcutStatus.value = ''
}
function clear(action) { props.preferences.shortcuts[action] = ''; shortcutStatus.value = '' }
function reset() {
  const item = { terminal: 'interaction', theme: 'theme', keys: 'shortcuts', display: 'display' }[props.panel]
  for (const key of preferenceItems[item]) props.preferences[key] = structuredClone(defaults[key])
  shortcutStatus.value = ''
}
</script>

<style scoped>
.terminal-settings { flex: 1; min-height: 0; padding: 32px 16px 16px; overflow: auto; }
.settings-content { width: min(100%, var(--workspace-page-width)); margin: 0 auto; }
.settings-heading { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-bottom: 22px; }
.settings-heading h1 { margin: 0 auto 0 0; font-size: 23px; font-weight: 600; line-height: 1.25; }
h2 { margin: 0 0 12px; font-size: 16px; font-weight: 600; }
.settings-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); margin-bottom: 24px; gap: 0 24px; padding: 4px 16px; border: 1px solid var(--color-border); border-radius: 4px; }
.settings-field { min-height: 52px; min-width: 0; display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 13px; }
.settings-field > :deep(.arco-input-wrapper), .settings-field > :deep(.arco-select-view) { width: min(53%, 220px); }
.settings-field > :deep(.arco-switch) { margin-left: auto; }
.keys-switch { width: min(100%, 225px); min-height: 40px; margin-bottom: 8px; }
p { margin: 8px 0 0; font-size: 12px; color: var(--color-text-3); }
.theme-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.theme-sample { min-width: 0; height: auto; padding: 0; overflow: hidden; flex-direction: column; align-items: stretch; border: 1px solid var(--color-border); text-align: left; }
.theme-sample b { display: flex; align-items: center; justify-content: space-between; padding: 10px 16px; border-bottom: 1px solid currentColor; border-color: color-mix(in srgb, currentColor 16%, transparent); }
.theme-sample[aria-pressed='true'] { outline: 2px solid var(--workspace-accent); outline-offset: -2px; }
.theme-preview { min-height: 124px; padding: 16px; overflow-x: auto; font: 13px/1.4 monospace; }
@media (max-width: 700px) {
  .terminal-settings { padding: 20px 10px; }
  .settings-grid, .theme-grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
