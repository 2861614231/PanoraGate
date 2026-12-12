import { saveAs } from 'file-saver'

export async function receiveDownload(res, name, size, handle, progress) {
  if (!res.ok || !res.headers.get('content-type')?.startsWith('application/octet-stream')) {
    throw new Error((await res.json().catch(() => null))?.msg || '下载失败')
  }
  const reader = res.body.getReader(), chunks = []
  let written = 0, sink
  try {
    if (handle) sink = await handle.createWritable()
    for (;;) {
      const { done, value } = await reader.read()
      if (done) break
      written += value.byteLength
      if (written > size) throw new Error('远程文件大小已变更')
      if (sink) await sink.write(value)
      else chunks.push(value)
      progress(written)
    }
    if (written !== size) throw new Error('文件未完整下载')
    if (sink) await sink.close()
    else saveAs(new Blob(chunks), name)
  } catch (error) {
    await reader.cancel().catch(() => {})
    await sink?.abort().catch(() => {})
    throw error
  }
}
