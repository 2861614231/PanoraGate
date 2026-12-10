import { VncFrameDecoder } from './vncFrameDecoder.js'
import { createDesktopWorkerRenderer } from './desktopWorkerRenderer.js'

const decoder = new VncFrameDecoder()
const renderer = createDesktopWorkerRenderer(data => self.postMessage(data))
let queue = Promise.resolve()
let failed = false
let image = null, cursorVersion = -1
self.onmessage = event => {
  const packet = event.data
  if (failed || renderer.handle(packet) || !(packet instanceof ArrayBuffer)) return
  queue = queue.then(async () => {
    await renderer.ready
    if (failed) return
    const result = decoder.consume(packet)
    if (!result.frame && !result.cursor) return
    const damage = result.frame ? decoder.takeDamage() : null
    const { canvas, context } = renderer
    const { width, height, cursor } = decoder
    let bitmap = null
    if (damage) {
      if (canvas) {
        if (canvas.width !== width) canvas.width = width
        if (canvas.height !== height) canvas.height = height
        // ImageData wraps the decoder's framebuffer; only the damaged region is uploaded.
        if (image?.data !== decoder.pixels) image = new ImageData(decoder.pixels, width, height)
        context.putImageData(image, 0, 0, damage.x, damage.y, damage.width, damage.height)
      } else bitmap = await createImageBitmap(patchImage(damage))
    }
    const transfer = bitmap ? [bitmap] : []
    const cursorState = { x: decoder.mouseX, y: decoder.mouseY, visible: Boolean(cursor) }
    if (cursorVersion !== decoder.cursorVersion) {
      cursorState.shape = cursor ? { ...cursor, pixels: cursor.pixels.slice() } : null
      if (cursorState.shape) transfer.push(cursorState.shape.pixels.buffer)
      cursorVersion = decoder.cursorVersion
    }
    self.postMessage({ type: 'frame', bitmap, rendered: Boolean(canvas), x: damage?.x ?? 0, y: damage?.y ?? 0,
      width, height, cursor: Boolean(cursor), cursorState, ack: result.ack || null }, transfer)
  }).catch(error => {
    if (failed) return
    failed = true
    self.postMessage({ type: 'error', message: error.message || 'VNC 图形解码失败' })
  })
}

function patchImage({ x, y, width, height }) {
  const stride = decoder.width * 4, rowBytes = width * 4, start = y * stride + x * 4
  if (width === decoder.width) return new ImageData(decoder.pixels.subarray(start, start + height * rowBytes), width, height)
  const pixels = new Uint8ClampedArray(height * rowBytes)
  for (let row = 0; row < height; row++) {
    const offset = start + row * stride
    pixels.set(decoder.pixels.subarray(offset, offset + rowBytes), row * rowBytes)
  }
  return new ImageData(pixels, width, height)
}
