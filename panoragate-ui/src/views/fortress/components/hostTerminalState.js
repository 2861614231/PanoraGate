import { buildGroupTree, UNGROUPED } from '../assets/hostGroups.js'

export const themes = {
  dark: { label: '深色', foreground: '#e6e6e6', background: '#161616', cursor: '#e6e6e6', selectionBackground: '#34527c' },
  light: { label: '浅色', foreground: '#202124', background: '#f6f7f9', cursor: '#202124', selectionBackground: '#bed6ff' },
  solarized: { label: 'Solarized', foreground: '#93a1a1', background: '#002b36', cursor: '#93a1a1', selectionBackground: '#36545c', black: '#073642', red: '#dc322f', green: '#859900', yellow: '#b58900', blue: '#268bd2', magenta: '#d33682', cyan: '#2aa198', white: '#eee8d5' },
  nord: { label: 'Nord', foreground: '#d8dee9', background: '#2e3440', cursor: '#d8dee9', selectionBackground: '#4c566a', black: '#3b4252', red: '#bf616a', green: '#a3be8c', yellow: '#ebcb8b', blue: '#81a1c1', magenta: '#b48ead', cyan: '#88c0d0', white: '#e5e9f0' },
  dracula: { label: 'Dracula', foreground: '#f8f8f2', background: '#282a36', cursor: '#f8f8f2', selectionBackground: '#44475a', black: '#21222c', red: '#ff5555', green: '#50fa7b', yellow: '#f1fa8c', blue: '#bd93f9', magenta: '#ff79c6', cyan: '#8be9fd', white: '#f8f8f2' }
}

export const shortcutActions = { search: '搜索输出', snippets: '打开命令片段', fullscreen: '切换全屏', screenshot: '终端截图' }
export const defaults = {
  theme: 'dark', fontFamily: 'monospace', fontSize: 14, lineHeight: 1, letterSpacing: 0,
  fontWeight: 'normal', fontWeightBold: 'bold', cursorStyle: 'block', cursorBlink: true,
  scrollback: 3000, fastScroll: true, altClickMovesCursor: true, rightClickSelectsWord: false,
  selectionChangeCopy: false, copyAutoTrim: false, enableUnicode: true,
  showStatus: true, toolbarActions: ['search', 'disconnect'],
  shortcutsEnabled: true, shortcuts: { search: 'Ctrl+Shift+F', snippets: '', fullscreen: '', screenshot: '' }
}

export const displayOptions = ['fontFamily', 'fontSize', 'lineHeight', 'letterSpacing', 'fontWeight', 'fontWeightBold', 'cursorStyle', 'cursorBlink']
export const interactionOptions = ['scrollback', 'altClickMovesCursor', 'rightClickSelectsWord']
export const preferenceItems = {
  interaction: [...interactionOptions, 'fastScroll', 'selectionChangeCopy', 'copyAutoTrim', 'enableUnicode'],
  theme: ['theme'],
  shortcuts: ['shortcutsEnabled', 'shortcuts'],
  display: [...displayOptions, 'showStatus', 'toolbarActions']
}

export function preferenceValue(item, settings) {
  return Object.fromEntries(preferenceItems[item].map(key => [key, settings[key] ?? defaults[key]]))
}

export function shortcutFromEvent(event) {
  if (event.isComposing || event.getModifierState?.('AltGraph') || event.altKey) return ''
  if (!!event.ctrlKey === !!event.metaKey || !event.shiftKey || !/^[a-z]$/i.test(event.key)) return ''
  return `${event.ctrlKey ? 'Ctrl' : 'Meta'}+Shift+${event.key.toUpperCase()}`
}

export const hostKey = host => `${host.fortressEndpointId}:${host.fortressAssetIpId}`
export const groupKey = host => host.assetGroupId || UNGROUPED

export function connectionGroups(groups, hosts) {
  const rows = new Map(groups.map(group => [group.id, group]))
  const counts = new Map()
  for (const host of hosts) {
    const leaf = groupKey(host)
    if (!rows.has(leaf)) rows.set(leaf, { id: leaf, groupName: host.assetGroupName || '未分组' })
    const path = new Set()
    for (let id = leaf; rows.has(id) && !path.has(id); id = rows.get(id).parentId) {
      path.add(id)
      counts.set(id, (counts.get(id) || 0) + 1)
    }
  }
  return buildGroupTree([...rows.values()].filter(group => counts.has(group.id)))
    .map(function decorate(group) {
      return { ...group, count: counts.get(group.id), children: group.children.map(decorate) }
    })
}

