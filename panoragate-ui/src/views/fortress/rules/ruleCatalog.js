// Dictionary values describe implemented capabilities; they do not install new engines.
export const supportedRuleTypes = ['COMMAND_BLACKLIST', 'COMMAND_WHITELIST', 'COMMAND_APPROVAL', 'SESSION_APPROVAL', 'PASS', 'DATE', 'CYCLE', 'TIME']
export const supportedCommandProtocols = ['ssh', 'mysql', 'postgresql', 'redis']
export const supportedMatchModes = ['contains', 'prefix', 'regex']

export const dictionaryTypes = {
  ruleTypes: 'fortress_rule_type',
  protocolOptions: 'fortress_command_protocol',
  matchOptions: 'fortress_rule_match_mode',
  weekOptions: 'fortress_rule_weekday',
  zoneOptions: 'fortress_rule_timezone',
  dateModeOptions: 'fortress_rule_date_mode',
  specialCharOptions: 'fortress_rule_special_char',
  ...Object.fromEntries(supportedCommandProtocols.flatMap(protocol => ['common', 'danger'].map(category => [
    `${protocol}_${category}`, `fortress_command_${protocol}_${category}`
  ])))
}

const supportedValues = {
  ruleTypes: supportedRuleTypes,
  protocolOptions: supportedCommandProtocols,
  matchOptions: supportedMatchModes,
  weekOptions: ['1', '2', '3', '4', '5', '6', '7'],
  dateModeOptions: ['allow', 'deny']
}

export function dictionaryOptions(key, rows = []) {
  const seen = new Set()
  return [...(Array.isArray(rows) ? rows : [])]
    .filter(row => row.status == null || row.status === '0')
    .sort((a, b) => Number(a.dictSort || 0) - Number(b.dictSort || 0))
    .flatMap(row => {
      const value = row.dictValue == null ? '' : String(row.dictValue)
      if (!value || seen.has(value) || (supportedValues[key] && !supportedValues[key].includes(value))) return []
      if (key === 'specialCharOptions' && [...value].length !== 1) return []
      seen.add(value)
      return [{ value: key === 'weekOptions' ? Number(value) : value, label: row.dictLabel || value }]
    })
}

export function preserveSelected(options = [], selected = []) {
  const values = Array.isArray(selected) ? selected : [selected]
  const result = [...options]
  for (const value of values) {
    if (value != null && value !== '' && !result.some(item => item.value === value)) {
      result.push({ value, label: `${value}（已停用或未配置）`, disabled: true })
    }
  }
  return result
}

export function optionLabel(options = [], value) {
  return options.find(item => item.value === value)?.label || String(value ?? '')
}

export function preferredValue(options = [], preferred) {
  return options.find(item => item.value === preferred)?.value ?? options[0]?.value ?? ''
}

export function commandOptions(catalog, protocols = [], ruleType) {
  if (protocols.length !== 1) return []
  const category = ruleType === 'COMMAND_WHITELIST' ? 'common' : 'danger'
  return catalog[`${protocols[0]}_${category}`] || []
}
