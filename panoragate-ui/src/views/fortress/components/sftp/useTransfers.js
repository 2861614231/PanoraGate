import { ref, computed, markRaw, onBeforeUnmount } from 'vue'
import * as api from '@/api/fortress/sftp'
import { join, validName } from './fileState'

export function useTransfers(id, refresh) {
  const jobs = ref([]), expanded = ref(true)
  const active = job => ['等待中', '传输中'].includes(job.state)
  const busy = computed(() => jobs.value.some(active))
  let sequence = 0, workers = 0, disposed = false
  function enqueue(policy, dir, name, file, handle, overwrite = false) {
    if (!validName(name)) throw new Error('文件名无效')
    jobs.value.push({ key: ++sequence, grantId: policy.id, dir, name, file, handle: handle && markRaw(handle), overwrite,
      operation: file ? 'UPLOAD' : 'DOWNLOAD', size: file?.size ?? 0, bytes: 0, speed: 0, state: '等待中', controller: markRaw(new AbortController()) })
    expanded.value = true
    runNext()
  }
  function clear() { jobs.value = jobs.value.filter(active) }
  function cancel(job) {
    if (!active(job)) return
    job.state = '已取消'
    job.controller.abort()
    if (job.ticket) api.cancel(id, job.ticket).catch(() => {})
    if (!job.started) job.file = job.handle = null
  }
  async function runNext() {
    if (disposed || workers >= 2) return
    const job = jobs.value.find(j => j.state === '等待中')
    if (!job) return
    workers++
    job.state = '传输中'
    job.started = performance.now()
    const { grantId, operation, size, overwrite, dir, name, controller: { signal } } = job
    function progress(bytes) {
      if (!active(job)) return
      job.bytes = bytes
      job.speed = bytes * 1000 / Math.max(1, performance.now() - job.started)
    }
    try {
      const { data } = await api.prepare(id, { grantId, operation, size, overwrite, path: join(dir, name) })
      job.ticket = data.id
      job.size = data.size
      if (signal.aborted) { await api.cancel(id, job.ticket); return }
      if (operation === 'UPLOAD') await api.upload(id, job.ticket, job.file, signal, progress)
      else await api.download(id, job.ticket, name, data.size, job.handle, signal, progress)
      if (!signal.aborted) {
        job.bytes = job.size
        job.state = '已完成'
        if (operation === 'UPLOAD' && !disposed) refresh(dir, grantId)
      }
    } catch (error) {
      if (!signal.aborted) {
        job.state = '失败'
        job.error = error.response?.data?.msg || error.message || '传输失败'
        if (job.ticket && !job.bytes && operation === 'DOWNLOAD' && !job.handle && job.size > 64 * 1024 * 1024) api.cancel(id, job.ticket).catch(() => {})
      }
    } finally {
      job.file = job.handle = null
      workers--
      runNext()
    }
  }
  function beforeUnload(event) { if (busy.value) { event.preventDefault(); event.returnValue = '' } }
  window.addEventListener('beforeunload', beforeUnload)
  onBeforeUnmount(() => {
    disposed = true
    window.removeEventListener('beforeunload', beforeUnload)
    jobs.value.forEach(cancel)
  })
  return { jobs, expanded, busy, active, enqueue, cancel, clear }
}
