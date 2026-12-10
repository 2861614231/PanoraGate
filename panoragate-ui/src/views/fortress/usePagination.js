import { ref, computed, watch, reactive, onBeforeUnmount } from 'vue'

export function useClientPagination(items, resetOn = []) {
  const page = ref(1), pageSize = ref(20)
  const total = computed(() => items.value.length)
  const pageRows = computed(() => items.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
  watch([total, pageSize], () => { page.value = Math.min(page.value, Math.max(1, Math.ceil(total.value / pageSize.value))) })
  if (resetOn.length) watch(resetOn, () => { page.value = 1 })
  return { page, pageSize, total, pageRows }
}

export function useRemoteList(fetcher, initial = {}) {
  const query = reactive({ protocol: '', status: '', keyword: '', ...initial })
  const page = ref(1), pageSize = ref(20), total = ref(0), rows = ref([]), loading = ref(false)
  let generation = 0, timer
  async function load() {
    clearTimeout(timer)
    const current = ++generation
    loading.value = true
    try {
      const { data } = await fetcher({ ...query, pageNum: page.value, pageSize: pageSize.value })
      if (current !== generation) return
      rows.value = data.items || []; total.value = data.total
      const last = Math.max(1, Math.ceil(total.value / pageSize.value))
      if (page.value > last) page.value = last
    } catch {
      if (current === generation) { rows.value = []; total.value = 0 }
    } finally { if (current === generation) loading.value = false }
  }
  function reset() { if (page.value === 1) load(); else page.value = 1 }
  watch([() => query.protocol, () => query.status], reset)
  watch(() => query.keyword, () => { generation++; clearTimeout(timer); timer = setTimeout(reset, 250) })
  watch(pageSize, reset)
  watch(page, load)
  onBeforeUnmount(() => { generation++; clearTimeout(timer) })
  return { query, page, pageSize, total, rows, loading, load, reset }
}
