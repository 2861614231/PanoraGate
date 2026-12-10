import { ref, computed, watch } from 'vue'
import { listAssets, getAsset } from '@/api/fortress'

export function useResources() {
  const assets = ref([]), assetId = ref(''), detail = ref(null), endpointId = ref(''), loading = ref(false)
  const endpoint = computed(() => detail.value?.endpoints.find(item => item.id === endpointId.value))
  let generation = 0
  const load = async () => { assets.value = (await listAssets()).data }
  watch(assetId, async id => {
    const current = ++generation
    endpointId.value = ''; detail.value = null; loading.value = false
    if (!id) return
    loading.value = true
    try {
      const response = await getAsset(id)
      if (current !== generation) return
      detail.value = response.data
      endpointId.value = response.data.endpoints[0]?.id || ''
    } finally { if (current === generation) loading.value = false }
  })
  return { assets, assetId, detail, endpointId, endpoint, loading, load }
}
