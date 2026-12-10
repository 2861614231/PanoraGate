import { supportedRuleTypes, supportedCommandProtocols, supportedMatchModes, optionLabel } from './ruleCatalog.js'

export const typeLabel = (type, options = []) => optionLabel(options, type)
export const isCommandType = type => ['COMMAND_BLACKLIST', 'COMMAND_WHITELIST', 'COMMAND_APPROVAL'].includes(type)
export const isApprovalType = type => ['SESSION_APPROVAL', 'COMMAND_APPROVAL'].includes(type)
export const MAX_SPECIAL_CHARS_LENGTH = 128

export function selectSpecialChar(value, char, checked) {
  if (!checked) return value.replaceAll(char, '')
  return !value.includes(char) && value.length + char.length <= MAX_SPECIAL_CHARS_LENGTH ? value + char : value
}

export function defaultContent(type) {
  const value = { extras: {} }
  if (isCommandType(type)) Object.assign(value, { matchMode: 'contains', patterns: [], protocols: ['ssh'] })
  if (isApprovalType(type)) Object.assign(value, { auditorIds: [], timeoutMinutes: 10 })
  if (type === 'PASS') Object.assign(value, { minLength: 12, minUpper: 1, minLower: 1, minDigit: 1, minSpecial: 1, specialChars: '!@#$%^&*' })
  if (type === 'DATE') Object.assign(value, { mode: 'deny', dateRanges: [null], zoneId: 'Asia/Shanghai' })
  if (type === 'CYCLE') Object.assign(value, { weekDays: [1, 2, 3, 4, 5], zoneId: 'Asia/Shanghai' })
  if (type === 'TIME') Object.assign(value, { timeRanges: [['09:00:00', '18:00:00']], zoneId: 'Asia/Shanghai' })
  return value
}

export function parseContent(type, raw) {
  if (!raw) return defaultContent(type)
  let value
  try { value = JSON.parse(raw) } catch { throw new Error('现有规则内容损坏，无法打开编辑') }
  if (!value || Array.isArray(value) || typeof value !== 'object') throw new Error('现有规则内容无效，无法打开编辑')
  const form = { ...defaultContent(type), ...value, extras: { ...value } }
  if (isCommandType(type)) {
    form.patterns = Array.isArray(value.patterns) ? [...value.patterns] : []
    form.protocols = Array.isArray(value.protocols) ? [...value.protocols] : []
  }
  if (isApprovalType(type)) form.auditorIds = Array.isArray(value.auditorIds) ? [...value.auditorIds] : []
  if (type === 'DATE') form.dateRanges = value.dates?.map(item => [item.from, item.to]) || [null]
  if (type === 'TIME') form.timeRanges = value.ranges?.map(item => item.map(time => time.length === 5 ? time + ':00' : time)) || [['', '']]
  if (type === 'CYCLE') form.weekDays = [...(value.weekDays || [])]
  if (type === 'PASS') {
    form.minLength = value.minLength ?? 1
    for (const field of ['minUpper', 'minLower', 'minDigit', 'minSpecial']) form[field] = value[field] ?? 0
    form.specialChars = typeof value.specialChars === 'string' ? value.specialChars : ''
  }
  return form
}

export function buildContent(type, form, global = false) {
  if (!supportedRuleTypes.includes(type)) throw new Error('请选择支持的规则类型')
  const value = { ...form.extras }
  if (isCommandType(type)) {
    value.patterns = [...new Set(form.patterns.map(item => item.trim()).filter(Boolean))]
    if (!value.patterns.length) throw new Error('请添加至少一条命令模式')
    if (value.patterns.length > 100 || value.patterns.some(item => item.length > 2048)) throw new Error('命令模式最多 100 条，每条最多 2048 个字符')
    if (!supportedMatchModes.includes(form.matchMode)) throw new Error('请选择匹配方式')
    if (form.matchMode === 'regex' && value.patterns.some(item => item.length > 128 || /\([^)]*(?:[+*{]|\|)[^)]*\)[+*{?]|(?:\+|\*|\{[^}]+})(?:\+|\*|\{)/.test(item) || item.includes('(?') || /\\[1-9]/.test(item))) throw new Error('请使用 128 字符内的简单正则，避免嵌套重复、前瞻和反向引用')
    value.matchMode = form.matchMode
    if (form.protocols.length) value.protocols = [...new Set(form.protocols)]
    else delete value.protocols
    if (value.protocols?.some(protocol => !supportedCommandProtocols.includes(protocol))) throw new Error('请选择支持的命令协议')
  }
  if (isApprovalType(type) && !global) {
    value.auditorIds = [...new Set(form.auditorIds)]
    if (!value.auditorIds.length || value.auditorIds.some(id => !Number.isSafeInteger(id) || id < 1)) throw new Error('请选择审核人')
    value.timeoutMinutes = integer(form.timeoutMinutes, 1, '审批超时')
  }
  if (type === 'PASS') {
    for (const [key, label] of [['minLength', '最小长度'], ['minUpper', '大写字母'], ['minLower', '小写字母'], ['minDigit', '数字'], ['minSpecial', '特殊字符']]) value[key] = integer(form[key], key === 'minLength' ? 1 : 0, label)
    value.specialChars = form.specialChars || ''
    if (value.minSpecial > 0 && !value.specialChars.length) throw new Error('请指定可计数的特殊字符')
  }
  if (type === 'DATE') {
    if (!['allow', 'deny'].includes(form.mode)) throw new Error('请选择日期限制方式')
    value.mode = form.mode
    if (!form.dateRanges.length || form.dateRanges.some(range => !range?.[0] || !range?.[1] || range[0] > range[1])) throw new Error('请补全每一段日期的开始和结束日期')
    value.dates = form.dateRanges.map(([from, to]) => ({ from, to }))
  }
  if (type === 'CYCLE') {
    if (!form.weekDays.length || form.weekDays.some(day => !Number.isInteger(day) || day < 1 || day > 7)) throw new Error('请选择允许登录的星期')
    value.weekDays = [...new Set(form.weekDays)].sort((a, b) => a - b)
  }
  if (type === 'TIME') {
    if (!form.timeRanges.length || form.timeRanges.some(range => !range || range.length !== 2 || range.some(time => !/^([01]\d|2[0-3]):[0-5]\d(?::[0-5]\d(?:\.\d{1,9})?)?$/.test(time)))) throw new Error('请补全每一段时间的开始和结束时间')
    value.ranges = form.timeRanges.map(range => [...range])
  }
  if (['DATE', 'CYCLE', 'TIME'].includes(type)) {
    try { new Intl.DateTimeFormat('en', { timeZone: form.zoneId }) } catch { throw new Error('请输入有效时区，如 Asia/Shanghai') }
    value.zoneId = form.zoneId
  }
  const serialized = JSON.stringify(value)
  if (serialized.length > 8192) throw new Error('规则内容过长，请减少命令或配置项')
  return serialized
}

function integer(value, min, label) {
  if (!Number.isInteger(value) || value < min || value > 2147483647) throw new Error(`${label}必须为不小于 ${min} 的整数`)
  return value
}

export function contentSummary(type, raw, global = false, catalog = {}) {
  try {
    const value = JSON.parse(raw)
    if (isCommandType(type)) {
      const protocols = value.protocols?.map(code => optionLabel(catalog.protocolOptions, code)).join(' / ') || '全部协议'
      return `${protocols} · ${optionLabel(catalog.matchOptions, value.matchMode) || '未配置匹配方式'} · ${(value.patterns || []).join('、')}`
    }
    if (type === 'SESSION_APPROVAL') return global ? '登录前审批 · 审核人沿用角色规则组' : `${value.auditorIds?.length || 0} 名审核人`
    if (type === 'PASS') return `长度 ≥ ${value.minLength || 1} · 大写 ${value.minUpper || 0} / 小写 ${value.minLower || 0} / 数字 ${value.minDigit || 0} / 特殊 ${value.minSpecial || 0}`
    if (type === 'DATE') return `${optionLabel(catalog.dateModeOptions, value.mode)} · ${(value.dates || []).map(item => `${item.from} ～ ${item.to}`).join('、')}`
    if (type === 'CYCLE') return `允许登录 · ${(value.weekDays || []).map(day => optionLabel(catalog.weekOptions, day)).join('、')}`
    if (type === 'TIME') return `${(value.ranges || []).map(range => range.join(' ～ ')).join('、')} · ${value.zoneId || 'Asia/Shanghai'}`
    return '未配置'
  } catch { return '规则内容异常' }
}

