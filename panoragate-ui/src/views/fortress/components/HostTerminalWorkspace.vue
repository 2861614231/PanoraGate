<template>
  <main ref="workspace" class="host-terminal" :class="{ 'workspace-light': preferences.theme === 'light' }">
    <header class="workspace-header">
      <div class="workspace-brand"><img :src="logo" alt="" /><strong>PanoraGate</strong></div>
      <ATabs v-model:active-key="currentPage" class="workspace-pages" type="card" editable hide-content
        :show-add-button="false" @delete="closePage">
        <ATabPane key="new" :closable="false"><template #title><IconPlus />新建连接</template></ATabPane>
        <ATabPane v-for="session in sessions" :key="session.id">
          <template #title><IconDesktop />{{ session.ipAddress }} · {{ session.connection.filesOnly ? 'SFTP' : protocolLabel(session.connection.protocol) }}</template>
        </ATabPane>
        <ATabPane v-for="entry in openedSettings" :key="entry.id">
          <template #title><component :is="entry.icon" />{{ entry.label }}</template>
        </ATabPane>
      </ATabs>
      <div class="workspace-header-actions">
        <AButton type="text" size="small" title="返回我的资产" aria-label="返回我的资产" @click="router.push({ name: 'FortressTargets' })"><IconArrowLeft /></AButton>
        <AButton type="text" size="small" :title="fullscreen ? '退出全屏' : '全屏模式'"
          :aria-label="fullscreen ? '退出全屏' : '全屏模式'" @click="toggleFullscreen">
          <IconFullscreenExit v-if="fullscreen" /><IconFullscreen v-else />
        </AButton>
      </div>
    </header>
    <p v-if="notice" class="workspace-notice" role="status">{{ notice }} <AButton size="mini" type="text" @click="notice = ''">关闭提示</AButton></p>
    <div v-if="preferenceFailed || saveFailed" class="workspace-notice" role="status">
      {{ preferenceFailed ? '无法读取终端设置。' : '终端设置未保存。' }}
      <AButton size="mini" @click="preferenceFailed ? fetchPreferences() : flushPreferences()">重试</AButton>
    </div>
    <div class="workspace-body">
      <nav class="workspace-rail workspace-rail-left" aria-label="终端工具和设置">
        <div class="rail-actions">
          <ATooltip content="新建连接" position="right" mini :show-arrow="false" popup-container=".host-terminal">
            <AButton size="small" :type="panel ? 'text' : 'primary'" aria-label="新建连接" @click="currentPage = 'new'"><IconPlus /></AButton>
          </ATooltip>
          <ATooltip content="打开命令片段" position="right" mini :show-arrow="false" popup-container=".host-terminal">
            <AButton size="small" type="text" aria-label="打开命令片段" :aria-pressed="snippetsOpen" @click="snippetsOpen = true"><IconCodeBlock /></AButton>
          </ATooltip>
        </div>
        <div class="rail-actions">
          <ATooltip content="截图" position="right" mini :show-arrow="false" popup-container=".host-terminal">
            <AButton size="small" type="text" aria-label="截图" :disabled="!activeSshConsole?.readyForCapture" @click="capture"><IconCamera /></AButton>
          </ATooltip>
          <ATooltip v-for="entry in settingsPages" :key="entry.id" :content="entry.label" position="right" mini :show-arrow="false" popup-container=".host-terminal">
            <AButton size="small" :type="panel === entry.id ? 'primary' : 'text'" :aria-label="entry.label" :aria-pressed="panel === entry.id"
              @click="openSettings(entry.id)"><component :is="entry.icon" /></AButton>
          </ATooltip>
        </div>
      </nav>
      <section class="workspace-main">
        <section v-show="currentPage === 'new'" class="connection-page">
          <div class="workspace-page-width">
            <h1>新建连接</h1>
            <div class="connection-heading">
              <ARadioGroup v-model="view" size="small" type="button" aria-label="资产视图">
                <ARadio value="groups">分组</ARadio><ARadio value="list">列表</ARadio>
                <ARadio value="favorites">收藏</ARadio><ARadio value="recent">最近连接</ARadio>
              </ARadioGroup>
              <AInput v-model="keyword" allow-clear :input-attrs="{ 'aria-label': '搜索授权资产' }" placeholder="名称 / 入口 / IP / 分组 / 协议">
                <template #prefix><IconSearch /></template>
              </AInput>
            </div>
          <div class="host-list-heading">
            <h2>授权资产</h2>
            <AButton size="mini" type="text" title="刷新授权" aria-label="刷新授权" :loading="loading" @click="$emit('refresh')"><IconRefresh /></AButton>
          </div>
          <div class="connection-grid" :class="{ 'show-groups': view === 'groups' }">
            <div v-if="view === 'groups'" class="workspace-groups">
              <ATree block-node :data="treeData" :field-names="{ key: 'id', title: 'groupName' }" :selected-keys="[group]"
                :default-expanded-keys="[ALL_HOSTS]" @select="keys => group = keys[0] ?? ALL_HOSTS">
                <template #title="item"><span class="group-label">{{ item.groupName }} <span class="group-count">{{ item.count }}</span></span></template>
              </ATree>
            </div>
            <div class="workspace-hosts">
              <div v-if="shownHosts.length" class="host-list">
                <div v-for="host in shownHosts" :key="hostKey(host)" class="host-row">
                  <button type="button" class="host-target" @click="$emit('select-host', host)">
                    <span class="host-icon"><IconDesktop /></span>
                    <span class="host-name" :title="host.assetName">{{ host.assetName }}<small v-if="host.componentName">{{ host.componentName }}</small></span>
                    <span class="host-address">{{ host.ipAddress }}:{{ host.port }}<small v-if="view === 'recent'">{{ recentLabel(host) }}</small></span>
                    <ATag color="arcoblue" size="small">{{ protocolLabel(host.protocol) }}</ATag>
                  </button>
                  <AButton class="host-favorite" size="mini" type="text" :disabled="!favoritesReady || favoriteWrites.has(hostKey(host))"
                    :aria-label="favorites.includes(hostKey(host)) ? '取消收藏' : '收藏资产'" @click="toggleFavorite(host)">
                    <IconStarFill v-if="favorites.includes(hostKey(host))" /><IconStar v-else />
                  </AButton>
                </div>
              </div>
              <AEmpty v-else :description="emptyDescription" />
              <AButton v-if="view === 'recent' && recentFailed" size="small" type="text" @click="fetchRecent">重试读取最近连接</AButton>
              <AButton v-if="favoritesFailed" size="small" type="text" @click="fetchFavorites">重试读取收藏</AButton>
            </div>
          </div>
          </div>
        </section>
        <TerminalSettings v-if="panel && preferencesReady" :panel="panel" :preferences="preferences" :saving="savingPreferences" @close="closePage(panel)" />
        <AEmpty v-else-if="panel && !preferenceFailed" class="settings-loading" description="正在读取终端设置…" />
        <div v-for="session in sessions" v-show="currentPage === session.id" :key="session.id" class="terminal-pane">
          <slot name="terminal" v-bind="{ session, preferences, active: currentPage === session.id,
            register: console => registerSshConsole(session.id, console), onShortcut: handleShortcut }" />
        </div>
      </section>
    </div>
    <ADrawer v-model:visible="snippetsOpen" title="命令片段" width="min(388px, 100vw)" :footer="false"
      unmount-on-close popup-container=".host-terminal" @close="activeSshConsole?.focus?.()">
      <TerminalSnippets v-if="snippetsOpen" :connected="activeSshConsole?.ready"
        @paste="command => useSnippet(command, false)" @execute="command => useSnippet(command, true)" />
    </ADrawer>
    <TerminalConnectionDialogLayer :id="connectionDialogId" />
  </main>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowReactive, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Button as AButton, Drawer as ADrawer, Empty as AEmpty, Input as AInput, Radio as ARadio,
  RadioGroup as ARadioGroup, TabPane as ATabPane, Tabs as ATabs, Tag as ATag, Tooltip as ATooltip, Tree as ATree } from '@arco-design/web-vue'
import { IconArrowLeft, IconCamera, IconCodeBlock, IconCommand, IconDesktop, IconFullscreen, IconFullscreenExit,
  IconLayout, IconPalette, IconPlus, IconRefresh, IconSearch, IconSettings, IconStar, IconStarFill } from '@arco-design/web-vue/es/icon'
import '@arco-design/web-vue/es/button/style/index.css'
import '@arco-design/web-vue/es/drawer/style/index.css'
import '@arco-design/web-vue/es/empty/style/index.css'
import '@arco-design/web-vue/es/input/style/index.css'
import '@arco-design/web-vue/es/input-number/style/index.css'
import '@arco-design/web-vue/es/radio/style/index.css'
import '@arco-design/web-vue/es/switch/style/index.css'
import '@arco-design/web-vue/es/tabs/style/index.css'
import '@arco-design/web-vue/es/tag/style/index.css'
import '@arco-design/web-vue/es/tooltip/style/index.css'
import '@arco-design/web-vue/es/trigger/style/index.css'
import '@arco-design/web-vue/es/tree/style/index.css'
import logo from '@/assets/logo/panoragate.svg'
import { loadFavorites, loadRecent, setFavorite } from '@/api/fortress/hostTerminal'
import { ALL_HOSTS, descendants } from '../assets/hostGroups.js'
import { connectionGroups, groupKey, hostKey } from './hostTerminalState.js'
import TerminalSettings from './TerminalSettings.vue'
import TerminalSnippets from './TerminalSnippets.vue'
import TerminalConnectionDialogLayer from './TerminalConnectionDialogLayer.vue'
import useTerminalPreferences from './useTerminalPreferences.js'

const props = defineProps({ hosts: { type: Array, required: true }, hostGroups: { type: Array, required: true },
  sessions: { type: Array, required: true }, loading: Boolean, connectionDialogId: { type: String, required: true } })
const emit = defineEmits(['select-host', 'refresh', 'close-session'])
const activeSession = defineModel('activeSession', { type: String, required: true })
const router = useRouter()
const workspace = ref(), fullscreen = ref(false), panel = ref(''), notice = ref(''), snippetsOpen = ref(false)
const settingsPages = [
  { id: 'display', label: '显示设置', icon: IconLayout },
  { id: 'keys', label: '快捷键设置', icon: IconCommand },
  { id: 'theme', label: '主题设置', icon: IconPalette },
  { id: 'terminal', label: '终端设置', icon: IconSettings }
]
const openedPanels = ref([])
const openedSettings = computed(() => openedPanels.value.map(id => settingsPages.find(entry => entry.id === id)))
const currentPage = computed({
  get: () => panel.value || activeSession.value,
  set: (page) => {
    if (settingsPages.some(entry => entry.id === page)) openSettings(page)
    else {
      panel.value = ''
      activeSession.value = page
    }
  }
})
const view = ref('groups'), keyword = ref(''), group = ref(ALL_HOSTS)
const { preferences, ready: preferencesReady, failed: preferenceFailed, saving: savingPreferences,
  saveFailed, load: fetchPreferences, flush: flushPreferences } = useTerminalPreferences()
const favorites = ref([]), favoritesReady = ref(false), favoritesFailed = ref(false)
const favoriteWrites = shallowReactive(new Set())
const recent = ref([]), recentLoading = ref(false), recentFailed = ref(false)
const sshConsoleRefs = shallowReactive(new Map())
const activeSshConsole = computed(() => sshConsoleRefs.get(currentPage.value))
const protocolLabel = protocol => protocol?.toUpperCase() || '未知'
const connectionTime = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short' })
const matchedHosts = computed(() => {
  const query = keyword.value.trim().toLowerCase()
  return props.hosts.filter(host => [host.assetName, host.componentName, host.ipAddress, host.assetGroupName, host.protocol]
    .some(value => String(value ?? '').toLowerCase().includes(query)))
})
const treeData = computed(() => [{ id: ALL_HOSTS, groupName: '全部分组', count: matchedHosts.value.length,
  children: connectionGroups(props.hostGroups, matchedHosts.value) }])
const targetKey = item => `${item.endpointId}:${item.ipId}`
const recentTimes = computed(() => new Map(recent.value.map(item => [targetKey(item), Date.parse(item.connectedAt)])))
const emptyDescription = computed(() => {
  if (props.loading) return '正在读取授权资产…'
  if (view.value === 'recent' && recentLoading.value) return '正在读取最近连接…'
  if (view.value === 'recent' && recentFailed.value) return '最近连接读取失败'
  return '没有匹配的授权资产'
})
const shownHosts = computed(() => {
  if (view.value === 'groups' && group.value !== ALL_HOSTS) {
    const selected = descendants(props.hostGroups, group.value)
    return matchedHosts.value.filter(host => selected.has(groupKey(host)))
  }
  if (view.value === 'favorites') return matchedHosts.value.filter(host => favorites.value.includes(hostKey(host)))
  if (view.value === 'recent') {
    const byId = new Map(matchedHosts.value.map(host => [hostKey(host), host]))
    return recent.value.map(item => byId.get(targetKey(item))).filter(Boolean)
  }
  return matchedHosts.value
})
watch(keyword, () => { group.value = ALL_HOSTS })
watch(() => props.sessions.length, (count, previousCount) => {
  if (count > previousCount) panel.value = ''
})
watch([view, currentPage], ([selectedView, page]) => {
  if (selectedView === 'recent' && page === 'new') fetchRecent()
})
async function fetchRecent() {
  if (recentLoading.value) return
  recentLoading.value = true
  try { recent.value = (await loadRecent()).data; recentFailed.value = false }
  catch { recent.value = []; recentFailed.value = true }
  finally { recentLoading.value = false }
}
async function fetchFavorites() {
  favoritesFailed.value = false
  try { favorites.value = (await loadFavorites()).data.map(targetKey); favoritesReady.value = true }
  catch { favoritesFailed.value = true }
}
function recentLabel(host) {
  const value = recentTimes.value.get(hostKey(host))
  return Number.isFinite(value) ? connectionTime.format(value) : ''
}
function registerSshConsole(id, console) { if (console) sshConsoleRefs.set(id, console); else sshConsoleRefs.delete(id) }
function useSnippet(command, execute) {
  notice.value = ''
  if (!activeSshConsole.value?.useSnippet?.(command, execute)) notice.value = '请先连接当前 SSH 会话。'
}
async function capture() {
  notice.value = ''
  try { await activeSshConsole.value?.capture() }
  catch { notice.value = '无法生成终端截图，请重试。' }
}
function handleShortcut(action) {
  if (action === 'snippets') snippetsOpen.value = !snippetsOpen.value
  if (action === 'fullscreen') toggleFullscreen()
  if (action === 'screenshot') capture()
}
async function toggleFavorite(host) {
  const id = hostKey(host)
  if (!favoritesReady.value || favoriteWrites.has(id)) return
  const selected = !favorites.value.includes(id)
  favoriteWrites.add(id)
  notice.value = ''
  try {
    await setFavorite(host.fortressEndpointId, host.fortressAssetIpId, selected)
    favorites.value = selected ? [...favorites.value, id] : favorites.value.filter(item => item !== id)
  } catch { notice.value = '收藏未保存，请重试。' }
  finally { favoriteWrites.delete(id) }
}
function openSettings(name) {
  if (!openedPanels.value.includes(name)) openedPanels.value.push(name)
  panel.value = name
}
function closePage(name) {
  if (props.sessions.some(session => session.id === name)) {
    if (sshConsoleRefs.get(name)?.confirmClose?.() === false) return
    emit('close-session', name)
    return
  }
  openedPanels.value = openedPanels.value.filter(id => id !== name)
  if (panel.value === name) panel.value = ''
}
function updateFullscreen() { fullscreen.value = document.fullscreenElement === workspace.value?.parentElement }
async function toggleFullscreen() {
  notice.value = ''
  try {
    if (fullscreen.value) await document.exitFullscreen()
    else await workspace.value.parentElement.requestFullscreen()
  } catch { notice.value = '浏览器未能切换到全屏模式。' }
}
onMounted(() => {
  document.addEventListener('fullscreenchange', updateFullscreen)
  fetchPreferences()
  fetchFavorites()
})
onBeforeUnmount(() => document.removeEventListener('fullscreenchange', updateFullscreen))
</script>

<style scoped>
.host-terminal {
  --workspace-header: #232323; --workspace-header-active: #434343; --workspace-rail: #2a2a2a;
  --workspace-surface: #1a1b1c; --workspace-toolbar: #343434; --workspace-accent: #7596ff;
  --workspace-page-width: 932px; --workspace-rail-width: 44px;
  --color-text-1: #eee; --color-text-2: #d2d2d2; --color-text-3: #aaa; --color-text-4: #888;
  --color-fill-1: #242424; --color-fill-2: #2b2b2b; --color-fill-3: #393939; --color-fill-4: #444;
  --color-border: #363636; --color-border-2: #363636; --color-bg-1: #1a1b1c; --color-bg-2: #232425; --color-bg-3: #2b2b2b; --color-bg-popup: #2b2b2b; --color-tooltip-bg: #3d3e3f;
  --color-neutral-3: #3a3a3a; --color-primary-light-1: #25304c; --color-primary-light-3: #526dbb;
  --border-radius-small: 3px; --border-radius-medium: 4px; --border-radius-circle: 50%;
  --primary-6: 56, 96, 255; --arcoblue-1: 37, 48, 76; --arcoblue-6: 125, 158, 255;
  --green-1: 30, 59, 40; --green-6: 103, 214, 135;
  position: relative; background: var(--workspace-surface); color: var(--color-text-1); height: 100dvh; min-height: 0; display: flex; flex-direction: column;
}
.workspace-light {
  --workspace-rail: #e3e6e9; --workspace-surface: #fefefe; --workspace-toolbar: #f1f2f3; --workspace-accent: #2456d5;
  --color-text-1: #202124; --color-text-2: #41464f; --color-text-3: #5b626f; --color-text-4: #747b88;
  --color-fill-1: #f1f3f6; --color-fill-2: #eaedf2; --color-fill-3: #e0e5ed; --color-fill-4: #d9e0ea;
  --color-border: #e3e6ec; --color-border-2: #e3e6ec; --color-bg-1: #fff; --color-bg-2: #fff; --color-bg-3: #f8f9fb; --color-bg-popup: #fff; --color-tooltip-bg: #1d2129;
  --color-neutral-3: #e1e4eb; --color-primary-light-1: #e9efff; --color-primary-light-3: #d6e2ff;
  --arcoblue-1: 232, 241, 255; --arcoblue-6: 36, 86, 213;
}
.host-terminal :deep(svg.arco-icon) { display: inline-block; width: 1em; height: 1em; vertical-align: -0.12em; flex: none; }
.workspace-header { display: flex; align-items: stretch; height: 44px; flex: none; background: var(--workspace-header); color: #eee; }
.workspace-brand { display: flex; align-items: center; flex: none; gap: 8px; padding: 0 10px; font-size: 16px; }
.workspace-brand img { width: 27px; height: 27px; }
.workspace-header-actions { display: flex; align-items: center; padding-inline: 3px; }
.workspace-header-actions :deep(.arco-btn-text:not(.arco-btn-disabled)) { color: #ddd; }
.workspace-header-actions :deep(.arco-btn) { display: inline-grid; place-items: center; width: 34px; padding: 0; }
.workspace-header-actions svg { font-size: 17px; flex: none; }
.workspace-pages { flex: 1; min-width: 0; --color-text-1: #f4f4f4; --color-text-2: #ddd; --color-text-3: #ccc; }
.workspace-pages :deep(.arco-tabs-nav), .workspace-pages :deep(.arco-tabs-nav-tab), .workspace-pages :deep(.arco-tabs-tab) { height: 44px; }
.workspace-pages :deep(.arco-tabs-tab) { background: none; border: 0; border-radius: 0; margin: 0; padding: 0 14px; }
.workspace-pages :deep(.arco-tabs-tab-active), .workspace-pages :deep(.arco-tabs-tab:hover) { background: var(--workspace-header-active); color: #eee; }
.workspace-pages :deep(.arco-tabs-nav::before) { display: none; }
.workspace-pages :deep(.arco-tabs-tab-title) { display: inline-flex; gap: 6px; align-items: center; white-space: nowrap; }
.workspace-pages :deep(.arco-tabs-tab-title svg) { flex: none; }
.workspace-pages :deep(.arco-tabs-tab-close-btn) { display: inline-flex; align-items: center; }
.workspace-notice { margin: 0; padding: 4px 16px; color: var(--workspace-accent); }
.workspace-body { display: flex; min-height: 0; flex: 1; }
.workspace-rail { display: flex; flex-direction: column; justify-content: space-between; width: var(--workspace-rail-width); flex: none; background: var(--workspace-rail); }
.rail-actions { display: grid; justify-items: center; padding: 7px 0; gap: 13px; }
.workspace-rail :deep(.arco-btn) { display: inline-grid; place-items: center; width: 30px; height: 30px; padding: 0; font-size: 20px; }
.workspace-rail :deep(.arco-btn-text:not(.arco-btn-disabled)) { color: var(--color-text-2); }
.workspace-main { flex: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; }
.connection-page { min-height: 0; flex: 1; padding: 32px 16px 16px; overflow: auto; }
.workspace-page-width { width: min(100%, var(--workspace-page-width)); margin: 0 auto; }
.connection-page h1 { margin: 0 0 22px; font-size: 23px; font-weight: 600; line-height: 1.25; }
.connection-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.connection-heading > :deep(.arco-input-wrapper) { width: min(100%, 36%); min-width: min(100%, 200px); }
.connection-heading :deep(.arco-radio-button.arco-radio-checked) { color: var(--workspace-accent); background: var(--color-fill-3); }
.host-list-heading { display: flex; justify-content: space-between; align-items: center; margin: 28px 0 12px; }
.host-list-heading h2 { margin: 0; font-size: 16px; font-weight: 600; }
.connection-grid { display: grid; gap: 32px; }
.connection-grid.show-groups { grid-template-columns: minmax(125px, 32%) minmax(0, 1fr); }
.host-row:hover, .host-row:focus-within { background: var(--color-fill-2); }
.group-label { display: flex; justify-content: space-between; gap: 8px; }
.group-count { color: var(--workspace-accent); }
.workspace-groups { overflow: auto; }
.workspace-groups :deep(.arco-tree-node-title), .workspace-groups :deep(.arco-tree-node-title-text) { flex: 1; min-width: 0; }
.workspace-groups :deep(.arco-tree-node-selected .arco-tree-node-title) { color: var(--workspace-accent); background: var(--color-fill-2); }
.workspace-hosts { min-width: 0; }
.host-list { border: 1px solid var(--color-border); border-radius: 4px; }
.host-row { display: flex; align-items: center; padding-right: 12px; }
.host-row + .host-row { border-top: 1px solid var(--color-border); }
.host-target { min-width: 0; flex: 1; display: grid; grid-template-columns: 32px minmax(70px, 1.12fr) minmax(82px, 1fr) auto; align-items: center; gap: 10px; padding: 11px 16px; border: 0; background: transparent; color: inherit; cursor: pointer; text-align: left; font-size: 13px; }
.host-icon { width: 32px; height: 32px; border-radius: 50%; display: grid; place-items: center; background: var(--color-fill-3); }
.host-name { min-width: 0; overflow-wrap: anywhere; }
.host-name small, .host-address small { display: block; color: var(--color-text-3); }
.host-address { font-size: 12px; overflow-wrap: anywhere; }
.host-favorite { display: inline-grid; place-items: center; width: 24px; padding: 0; font-size: 16px; }
.host-favorite[aria-label='取消收藏'] { color: #e8ab23; }
.terminal-pane { flex: 1; min-height: 0; min-width: 0; display: flex; }
.settings-loading { margin: auto; }
.host-terminal :deep(.arco-drawer) { background: var(--color-bg-2); }
@media (max-width: 680px) {
  .host-terminal { --workspace-rail-width: 36px; }
  .workspace-brand strong { display: none; }
  .workspace-brand { padding-inline: 5px; }
  .workspace-pages :deep(.arco-tabs-tab) { padding-inline: 8px; }
  .connection-page { padding: 20px 10px; }
  .connection-heading > :deep(.arco-input-wrapper) { width: 100%; }
  .connection-grid.show-groups { grid-template-columns: 1fr; gap: 8px; }
  .workspace-groups { max-height: 120px; overflow: auto; }
  .host-target { grid-template-columns: 26px minmax(45px, 1fr) minmax(66px, 1fr); gap: 6px; padding-inline: 7px; }
  .host-icon { width: 26px; height: 26px; }
  .host-row { padding-right: 4px; }
  .host-target :deep(.arco-tag) { display: none; }
}
</style>
