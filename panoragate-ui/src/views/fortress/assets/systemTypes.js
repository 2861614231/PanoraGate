export const systemTypeDictionary = 'fortress_system_type'

// Compare legacy asset codes without changing the value saved on the asset.
function comparableValue(value) {
  const code = String(value ?? '').trim().toLowerCase()
  if (code === 'win') return 'windows'
  if (code === 'liunx') return 'linux'
  return code
}

export function isWindowsSystemType(value) {
  return comparableValue(value) === 'windows'
}

export function systemTypeOptions(rows = []) {
  const seen = new Set()
  return [...(Array.isArray(rows) ? rows : [])]
    .filter(row => row.status == null || row.status === '0')
    .sort((a, b) => Number(a.dictSort || 0) - Number(b.dictSort || 0))
    .flatMap(row => {
      const value = String(row.dictValue ?? '')
      if (!value || value.length > 64 || seen.has(value)) return []
      seen.add(value)
      return [{value, label: row.dictLabel || value}]
    })
}

export function systemTypeLabel(options, value) {
  if (!value) return '未设置系统类型'
  return options.find(item => item.value === value)?.label
    || options.find(item => comparableValue(item.value) === comparableValue(value))?.label
    || value
}

export function preserveSystemType(options, value) {
  if (!value || options.some(item => item.value === value)) return options
  return [...options, {value, label: `${systemTypeLabel(options, value)}（历史值或已停用）`, disabled: true}]
}

export function canSaveSystemType(options, value, original) {
  // The field remains optional, and unchanged legacy/disabled values remain valid.
  return !value || value === original || options.some(item => item.value === value)
}
