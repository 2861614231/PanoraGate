import { onBeforeUnmount, ref, watch } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { loadPreferences, savePreference } from '@/api/fortress/hostTerminal'
import { defaults, preferenceItems, preferenceValue } from './hostTerminalState.js'

export default function useTerminalPreferences() {
  const preferences = ref(structuredClone(defaults))
  const ready = ref(false), loading = ref(false), failed = ref(false)
  const saving = ref(false), saveFailed = ref(false)
  const pending = new Map()
  let inFlight, timer

  async function load() {
    if (loading.value || ready.value) return
    loading.value = true
    failed.value = false
    try {
      const { data } = await loadPreferences()
      for (const item of Object.keys(preferenceItems)) {
        if (data?.[item]) Object.assign(preferences.value, preferenceValue(item, data[item]))
      }
      ready.value = true
    } catch { failed.value = true }
    finally { loading.value = false }
  }

  function flush() {
    clearTimeout(timer)
    if (inFlight || !pending.size) return inFlight
    saving.value = true
    saveFailed.value = false
    inFlight = (async () => {
      for (const [item, value] of pending) {
        pending.delete(item)
        try { await savePreference(item, value) }
        catch {
          if (!pending.has(item)) pending.set(item, value)
          saveFailed.value = true
          break
        }
      }
    })().finally(() => { saving.value = false; inFlight = undefined })
    return inFlight
  }

  for (const item of Object.keys(preferenceItems)) {
    watch(() => JSON.stringify(preferenceValue(item, preferences.value)), snapshot => {
      if (!ready.value) return
      pending.set(item, JSON.parse(snapshot))
      clearTimeout(timer)
      timer = setTimeout(flush, 500)
    }, { flush: 'sync' })
  }
  onBeforeRouteLeave(() => flush())
  onBeforeUnmount(() => { clearTimeout(timer) })
  return { preferences, ready, loading, failed, saving, saveFailed, load, flush }
}
