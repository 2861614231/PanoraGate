import { computed, ref } from 'vue'

export function protocolChoices(entries) {
  return [...new Set(entries.map(entry => entry.protocol))]
}

export function targetForProtocol(entries, protocol, preferredIpId) {
  const matches = entries.filter(entry => entry.protocol === protocol)
  return matches.find(entry => entry.fortressAssetIpId === preferredIpId) || matches[0]
}

export function useConnectionCredentials(target, accounts) {
  const selectedLogin = ref(''), approvalId = ref(null)
  const username = ref(''), password = ref(''), database = ref('')
  const managedAccount = computed(() => accounts.value.find(account => account.id === selectedLogin.value))
  const manualMode = computed(() => selectedLogin.value === 'manual' && !!target.value?.manualLogin)
  const loginOptions = computed(() => [
    ...(target.value?.manualLogin ? [{ id: 'manual', label: '手动输入' }] : []),
    ...accounts.value.map(account => ({ id: account.id, label: account.account }))
  ])
  const needsUsername = computed(() => target.value?.protocol !== 'vnc')
  const needsDatabase = computed(() => manualMode.value && ['mysql', 'postgresql'].includes(target.value?.protocol))
  const needsAccountPassword = computed(() => managedAccount.value?.passwordConfigured === false)
  const passwordEditable = computed(() => manualMode.value || needsAccountPassword.value)
  const manualUsername = computed(() => needsUsername.value ? username.value : '')
  const approvalIdentity = computed(() => {
    if (manualMode.value) return !needsUsername.value || manualUsername.value.trim() ? { manualUsername: manualUsername.value } : null
    return managedAccount.value ? { accountId: managedAccount.value.id } : null
  })
  const canConnect = computed(() => !!approvalIdentity.value && (!passwordEditable.value || !!password.value) &&
    (!needsDatabase.value || !!database.value.trim()))

  function reset() { selectedLogin.value = ''; username.value = ''; password.value = ''; database.value = ''; approvalId.value = null }
  function selectLogin(id) {
    reset()
    if (!loginOptions.value.some(option => option.id === id)) return
    selectedLogin.value = id
    username.value = managedAccount.value?.account || ''
  }
  function selectDefaultLogin() {
    if (accounts.value.length === 1) selectLogin(accounts.value[0].id)
    else if (loginOptions.value.length === 1) selectLogin(loginOptions.value[0].id)
  }
  function updateUsername(value) {
    if (!manualMode.value || !needsUsername.value) return
    username.value = value; approvalId.value = null
  }
  function selectApproval(row) {
    selectLogin(row.accountId)
    if (!selectedLogin.value) return
    if (manualMode.value) username.value = row.accountName || ''
    approvalId.value = row.id
  }
  function connectionIdentity() {
    if (!canConnect.value) return null
    if (!manualMode.value) return { accountId: managedAccount.value.id, approvalId: approvalId.value,
      ...(passwordEditable.value ? { accountPassword: password.value } : {}) }
    return { approvalId: approvalId.value,
      manualLogin: { username: manualUsername.value, password: password.value, database: database.value.trim() || undefined } }
  }

  return { selectedLogin, loginOptions, username, password, database, approvalId, manualMode, needsUsername, needsDatabase,
    passwordEditable, needsAccountPassword, approvalIdentity, canConnect, selectLogin, selectDefaultLogin, updateUsername, selectApproval, connectionIdentity, reset }
}
