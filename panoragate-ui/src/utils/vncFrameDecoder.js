import { Inflate } from './vendor/pako.esm.mjs'

const MAGIC = 0x534d5641
const LIMIT = 128 * 1024 * 1024
const crcTable = Uint32Array.from({ length: 256 }, (_, value) => {
  for (let i = 0; i < 8; i++) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1
  return value >>> 0
})
export function recordCrc(bytes) {
  let value = 0xffffffff
  for (let i = 0; i < bytes.length; i++) {
    if (i >= 28 && i < 32) continue
    value = crcTable[(value ^ bytes[i]) & 255] ^ (value >>> 8)
  }
  return (value ^ 0xffffffff) >>> 0
}

/** No DOM dependencies: the same decoder is used by the viewer Worker and fixture tests. */
export class VncFrameDecoder {
  constructor() {
    this.sequence = 0n
    this.timestamp = 0n
    this.width = 0
    this.height = 0
    this.pixels = null
    this.damage = null
    this.pendingFrame = false
    this.cursor = null
    this.cursorVersion = 0
    this.mouseX = 0
    this.mouseY = 0
    this.inflater = null
  }
  resize(width, height) {
    if (width < 1 || height < 1 || width > 7680 || height > 4320) throw new Error('VNC 桌面尺寸无效')
    this.width = width
    this.height = height
    this.pixels = new Uint8ClampedArray(width * height * 4)
    for (let i = 3; i < this.pixels.length; i += 4) this.pixels[i] = 255
    this.damage = { x: 0, y: 0, width, height }
  }
  consume(buffer) {
    if (!(buffer instanceof ArrayBuffer) || buffer.byteLength < 32) throw new Error('VNC 记录不完整')
    const view = new DataView(buffer)
    const length = view.getUint32(24)
    if (view.getUint32(0) !== MAGIC || view.getUint8(4) !== 1 || view.getUint16(6) !== 0 || length > LIMIT || length + 32 !== buffer.byteLength) throw new Error('VNC 记录格式错误')
    const sequence = view.getBigUint64(8)
    const timestamp = view.getBigUint64(16)
    if (sequence !== this.sequence + 1n || timestamp < this.timestamp) throw new Error('VNC 增量记录顺序错误')
    if (recordCrc(new Uint8Array(buffer)) !== view.getUint32(28)) throw new Error('VNC 记录校验失败')
    this.sequence = sequence
    this.timestamp = timestamp
    const type = view.getUint8(5)
    const payload = new Uint8Array(buffer, 32)
    if (!this.pixels && type !== 1) throw new Error('VNC 缺少初始状态')
    if (type === 1) {
      if (sequence !== 1n || length !== 8) throw new Error('VNC 初始状态错误')
      this.resize(view.getUint32(32), view.getUint32(36))
      return { resize: true }
    }
    if (type === 2) { this.rectangle(payload); this.pendingFrame = true; return {} }
    if (type === 3) {
      if (length !== 0) throw new Error('VNC 帧提交错误')
      this.pendingFrame = false
      return { frame: true, ack: sequence.toString() }
    }
    if (type === 4) {
      if (length === 6 && payload[0] === 5) {
        const x = (payload[2] << 8) | payload[3], y = (payload[4] << 8) | payload[5]
        const moved = x !== this.mouseX || y !== this.mouseY
        this.mouseX = x; this.mouseY = y
        if (moved && this.cursor && !this.pendingFrame) return { cursor: true }
      }
      return {}
    }
    if (type === 5 || type === 6) return {}
    throw new Error('VNC 记录类型不受支持')
  }
  region(x, y, width, height) {
    if (width < 1 || height < 1 || x < 0 || y < 0 || x > this.width - width || y > this.height - height) throw new Error('VNC 图形区域越界')
  }
  fill(x, y, width, height, color) {
    for (let row = y; row < y + height; row++) {
      let index = (row * this.width + x) * 4
      for (let col = 0; col < width; col++, index += 4) {
        this.pixels[index] = color[2]
        this.pixels[index + 1] = color[1]
        this.pixels[index + 2] = color[0]
        this.pixels[index + 3] = 255
      }
    }
  }
  raw(x, y, width, height, bytes) {
    for (let row = 0; row < height; row++) {
      let dst = ((y + row) * this.width + x) * 4
      let src = row * width * 4
      for (let col = 0; col < width; col++, dst += 4, src += 4) {
        this.pixels[dst] = bytes[src + 2]
        this.pixels[dst + 1] = bytes[src + 1]
        this.pixels[dst + 2] = bytes[src]
        this.pixels[dst + 3] = 255
      }
    }
  }
  rectangle(bytes) {
    if (bytes.length < 12) throw new Error('VNC 矩形头不完整')
    const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
    const x = view.getUint16(0), y = view.getUint16(2), width = view.getUint16(4), height = view.getUint16(6)
    const encoding = view.getInt32(8)
    let offset = 12
    const take = length => {
      if (!Number.isSafeInteger(length) || length < 0 || length > bytes.length - offset) throw new Error('VNC 图形数据不完整')
      const result = bytes.subarray(offset, offset + length)
      offset += length
      return result
    }
    if (encoding === -223) { this.resize(width, height) }
    else if (encoding === -232) { this.mouseX = x; this.mouseY = y }
    else if (encoding === -239) {
      if (width > 512 || height > 512 || (width > 0 && x >= width) || (height > 0 && y >= height)) throw new Error('VNC 光标无效')
      const bgrx = take(width * height * 4), stride = Math.ceil(width / 8), mask = take(stride * height)
      this.cursor = null
      if (width && height) {
        const pixels = new Uint8ClampedArray(bgrx.length)
        for (let row = 0; row < height; row++) for (let col = 0; col < width; col++) {
          if (!(mask[row * stride + (col >> 3)] & (0x80 >> (col & 7)))) continue
          const i = (row * width + col) * 4
          pixels[i] = bgrx[i + 2]; pixels[i + 1] = bgrx[i + 1]; pixels[i + 2] = bgrx[i]; pixels[i + 3] = 255
        }
        this.cursor = { width, height, hotX: x, hotY: y, pixels }
      }
      this.cursorVersion++
    } else {
      this.region(x, y, width, height)
      if (encoding === 0) this.raw(x, y, width, height, take(width * height * 4))
      else if (encoding === 1) {
        const source = take(4)
        const sx = (source[0] << 8) | source[1], sy = (source[2] << 8) | source[3]
        this.region(sx, sy, width, height)
        for (let i = 0; i < height; i++) {
          const row = y > sy ? height - 1 - i : i
          const from = ((sy + row) * this.width + sx) * 4
          this.pixels.copyWithin(((y + row) * this.width + x) * 4, from, from + width * 4)
        }
      } else if (encoding === 2) {
        const countBytes = take(4)
        const count = new DataView(countBytes.buffer, countBytes.byteOffset, 4).getUint32(0)
        this.fill(x, y, width, height, take(4))
        if (count > (bytes.length - offset) / 12) throw new Error('VNC RRE 数量错误')
        for (let i = 0; i < count; i++) {
          const color = take(4), position = take(8)
          const sub = new DataView(position.buffer, position.byteOffset, 8)
          const rx = sub.getUint16(0), ry = sub.getUint16(2), rw = sub.getUint16(4), rh = sub.getUint16(6)
          if (!rw || !rh || rx > width - rw || ry > height - rh) throw new Error('VNC RRE 子区域越界')
          this.fill(x + rx, y + ry, rw, rh, color)
        }
      } else if (encoding === 5) {
        let background = null, foreground = null
        for (let ty = 0; ty < height; ty += 16) for (let tx = 0; tx < width; tx += 16) {
          const tw = Math.min(16, width - tx), th = Math.min(16, height - ty), flags = take(1)[0]
          if (flags & ~31) throw new Error('VNC Hextile 标志错误')
          if (flags & 1) { this.raw(x + tx, y + ty, tw, th, take(tw * th * 4)); continue }
          if (flags & 2) background = take(4)
          if (flags & 4) foreground = take(4)
          if (!background) throw new Error('VNC Hextile 缺少背景色')
          this.fill(x + tx, y + ty, tw, th, background)
          if (flags & 8) {
            const count = take(1)[0]
            for (let i = 0; i < count; i++) {
              const color = flags & 16 ? take(4) : foreground
              if (!color) throw new Error('VNC Hextile 缺少前景色')
              const position = take(2), rx = position[0] >> 4, ry = position[0] & 15, rw = (position[1] >> 4) + 1, rh = (position[1] & 15) + 1
              if (rx > tw - rw || ry > th - rh) throw new Error('VNC Hextile 子区域越界')
              this.fill(x + tx + rx, y + ty + ry, rw, rh, color)
            }
          }
        }
      } else if (encoding === 6) {
        const size = take(4), length = new DataView(size.buffer, size.byteOffset, 4).getUint32(0)
        const compressed = take(length), expected = width * height * 4
        if (!this.inflater || this.inflater.ended) this.inflater = new Inflate({ chunkSize: 65536 })
        const chunks = []
        let total = 0
        this.inflater.onData = chunk => {
          total += chunk.length
          if (total > expected) throw new Error('VNC Zlib 解压数据超过矩形大小')
          chunks.push(chunk.slice())
        }
        if (!this.inflater.push(compressed, 2) || this.inflater.err) throw new Error('VNC Zlib 解压失败')
        // Pako 2 retains a partial output buffer on a streaming Z_SYNC_FLUSH boundary.
        // Drain that buffer while preserving the inflater dictionary for the next rectangle.
        if (!this.inflater.ended && this.inflater.strm.next_out) {
          this.inflater.onData(this.inflater.strm.output.subarray(0, this.inflater.strm.next_out))
          this.inflater.strm.next_out = 0
          this.inflater.strm.avail_out = 0
        }
        if (total !== expected) throw new Error('VNC Zlib 解压数据大小错误')
        const pixels = new Uint8Array(expected)
        let position = 0
        for (const chunk of chunks) { pixels.set(chunk, position); position += chunk.length }
        this.raw(x, y, width, height, pixels)
      } else throw new Error(`VNC 编码不受支持：${encoding}`)
      this.markDamage(x, y, width, height)
    }
    if (offset !== bytes.length) throw new Error('VNC 矩形存在多余数据')
  }
  markDamage(x, y, width, height) {
    const previous = this.damage
    if (!previous) { this.damage = { x, y, width, height }; return }
    const left = Math.min(x, previous.x), top = Math.min(y, previous.y)
    this.damage = { x: left, y: top, width: Math.max(x + width, previous.x + previous.width) - left,
      height: Math.max(y + height, previous.y + previous.height) - top }
  }
  takeDamage() {
    const damage = this.damage
    this.damage = null
    return damage
  }
}
