import { RdpFrameDecoder } from './rdpFrameDecoder.js'
import { RdpRecordAssembler } from './rdpRecordAssembler.js'
import { createDesktopWorkerRenderer } from './desktopWorkerRenderer.js'

const decoder = new RdpFrameDecoder({ createCanvas: typeof OffscreenCanvas === 'undefined' ? null : (width, height) => new OffscreenCanvas(width, height) })
const records = new RdpRecordAssembler()
const renderer = createDesktopWorkerRenderer(data => self.postMessage(data))
let queue = Promise.resolve()
let failed = false
let bufferedBytes = 0
let decodingBytes = 0
let frameTiming = null
let cursorVersion = -1
self.onmessage = event => {
  if (failed) return
  const packet = event.data
  if (renderer.handle(packet)) return
  // 默认传可转移的 ArrayBuffer；诊断模式才附带浏览器主线程的收包时间。
  const timed = Number.isFinite(packet?.receivedAt)
  const buffer = timed ? packet.buffer : packet
  if (!(buffer instanceof ArrayBuffer)) return
  bufferedBytes += buffer.byteLength
  if (bufferedBytes + records.bufferedBytes + decodingBytes > 160 * 1024 * 1024) { fail(new Error('RDP 图形处理积压超过上限')); return }
  queue = queue.then(async () => {
    try {
      await renderer.ready
      if (failed) return
      for (const record of records.consume(buffer)) {
        decodingBytes = record === buffer ? 0 : record.byteLength
        checkBacklog()
        const started = timed ? performance.now() : 0
        const result = await decoder.consume(record)
        if (timed) {
          if (!frameTiming && decoder.activeFrame !== null) frameTiming = { receivedAt: packet.receivedAt, decodeMs: 0 }
          if (frameTiming) frameTiming.decodeMs += performance.now() - started
        }
        if (failed) return
        if (!result.frame) continue
        const renderStart = frameTiming ? performance.now() : 0
        const patch = decoder.presentation()
        const { canvas: renderCanvas, context: renderContext } = renderer
        let bitmap = null
        if (renderCanvas) {
          if (renderCanvas.width !== decoder.width || renderCanvas.height !== decoder.height) {
            renderCanvas.width = decoder.width; renderCanvas.height = decoder.height
          }
          if (patch?.canvas) renderContext.drawImage(patch.canvas, patch.x, patch.y, patch.width, patch.height, patch.x, patch.y, patch.width, patch.height)
          else if (patch) renderContext.putImageData(new ImageData(patch.pixels, patch.width, patch.height), patch.x, patch.y)
        } else if (patch) bitmap = patch.canvas
          ? await createImageBitmap(patch.canvas, patch.x, patch.y, patch.width, patch.height)
          : await createImageBitmap(new ImageData(patch.pixels, patch.width, patch.height))
        if (failed) { bitmap?.close(); return }
        const cursorState = { x: decoder.mouseX, y: decoder.mouseY, visible: Boolean(decoder.cursor) }
        const transfer = bitmap ? [bitmap] : []
        if (cursorVersion !== decoder.cursorVersion) {
          cursorState.shape = decoder.cursor ? { ...decoder.cursor, pixels: decoder.cursor.pixels.slice() } : null
          if (cursorState.shape) transfer.push(cursorState.shape.pixels.buffer)
          cursorVersion = decoder.cursorVersion
        }
        const timing = result.ack ? frameTiming : null
        if (timing) { timing.workerDrawMs = performance.now() - renderStart; frameTiming = null }
        self.postMessage({ type: 'frame', timing, bitmap, rendered: Boolean(renderCanvas), x: patch?.x || 0, y: patch?.y || 0,
          width: decoder.width, height: decoder.height, cursor: Boolean(decoder.cursor), cursorState, ack: result.ack || null }, transfer)
      }
      decodingBytes = 0
      checkBacklog()
    } finally { decodingBytes = 0; bufferedBytes -= buffer.byteLength }
  }).catch(fail)
}
function checkBacklog() {
  if (bufferedBytes + records.bufferedBytes + decodingBytes > 160 * 1024 * 1024) throw new Error('RDP 图形处理积压超过上限')
}
function fail(error) {
  if (failed) return
  failed = true; records.close(); decoder.close()
  self.postMessage({ type: 'error', message: error.message || 'RDP 图形解码失败' })
}
