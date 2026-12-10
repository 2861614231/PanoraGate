import { computed, onActivated, onMounted, ref } from 'vue'
import { getDicts } from '@/api/system/dict/data'
import { dictionaryTypes, dictionaryOptions } from './ruleCatalog'

export function useRuleDictionaries(keys = Object.keys(dictionaryTypes)) {
  const catalog = ref(Object.fromEntries(keys.map(key => [key, []])))
  const loading = ref(false), failures = ref([])
  const error = computed(() => failures.value.length ? `字典加载失败：${failures.value.join('、')}` : '')
  let inFlight
  function refresh() {
    if (inFlight) return inFlight
    loading.value = true
    inFlight = Promise.allSettled(keys.map(key => getDicts(dictionaryTypes[key]))).then(results => {
      const next = {}, failed = []
      results.forEach((result, index) => {
        const key = keys[index]
        // A failed/empty dictionary must not restore frontend constants or stale choices.
        next[key] = result.status === 'fulfilled' ? dictionaryOptions(key, result.value.data) : []
        if (result.status === 'rejected') failed.push(dictionaryTypes[key])
      })
      catalog.value = next
      failures.value = failed
    }).finally(() => { loading.value = false; inFlight = null })
    return inFlight
  }
  // Read on entry and each editor opening so admin edits apply without logging in again.
  onMounted(refresh)
  onActivated(refresh)
  return { catalog, loading, error, refresh }
}
