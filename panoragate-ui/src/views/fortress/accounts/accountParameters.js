import { isWindowsSystemType } from '../assets/systemTypes.js'

const targetTlsKey = 'tlsMode'

export function editableAccountParamFields(fields, { targetTlsInputEnabled = false, editing = false, systemType } = {}) {
  if (targetTlsInputEnabled && !editing && isWindowsSystemType(systemType)) return fields
  return fields.filter(field => field.key !== targetTlsKey)
}

export function initialAccountParams(fields, editing) {
  const params = Object.fromEntries(fields
    .filter(field => field.key !== targetTlsKey && field.defaultValue != null)
    .map(field => [field.key, field.defaultValue]))
  const tlsField = fields.find(field => field.key === targetTlsKey)
  // An edited account keeps its existing TLS mode; omit it from parameter replacement.
  if (!editing && tlsField?.options?.some(option => option.value === 'disable')) params[targetTlsKey] = 'disable'
  return params
}
