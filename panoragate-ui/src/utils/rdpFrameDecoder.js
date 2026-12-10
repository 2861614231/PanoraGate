// SMRG v1. Codec payloads keep their RDP byte order; envelope fields are big endian.
// Planar RLE / YCoCg follows the FreeRDP reference implementation (Apache-2.0):
// Copyright 2013 Marc-Andre Moreau <marcandre.moreau@gmail.com>;
// Copyright 2016 Armin Novak and Thincast Technologies GmbH;
// Copyright 2014 Hewlett-Packard Development Company, L.P. (YCoCg).
// Licensed under the Apache License, Version 2.0. You may obtain a copy at
// https://www.apache.org/licenses/LICENSE-2.0 . Distributed on an AS IS BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
const MAGIC = 0x534d5247
const MAX_PAYLOAD = 128 * 1024 * 1024
const MAX_ALLOCATED = 512 * 1024 * 1024
const MAX_CACHE = 256 * 1024 * 1024
const OPAQUE_BLACK = new Uint32Array(Uint8Array.of(0, 0, 0, 255).buffer)[0]
const LITTLE_ENDIAN = new Uint8Array(Uint32Array.of(1).buffer)[0] === 1
const crcTable = Uint32Array.from({ length: 256 }, (_, value) => {
  for (let bit = 0; bit < 8; bit++) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1
  return value >>> 0
})
const crcTables = [crcTable]
for (let index = 1; index < 8; index++) {
  crcTables.push(Uint32Array.from(crcTables[index - 1], value => crcTable[value & 255] ^ (value >>> 8)))
}
const [crcTable0, crcTable1, crcTable2, crcTable3, crcTable4, crcTable5, crcTable6, crcTable7] = crcTables
export function recordCrc(bytes) {
  let crc = 0xffffffff
  for (let offset = 0; offset < Math.min(28, bytes.length); offset++) crc = crcTable[(crc ^ bytes[offset]) & 255] ^ (crc >>> 8)
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  let offset = 32
  for (; offset + 8 <= bytes.length; offset += 8) {
    const first = crc ^ view.getUint32(offset, true), second = view.getUint32(offset + 4, true)
    crc = crcTable7[first & 255] ^ crcTable6[(first >>> 8) & 255]
      ^ crcTable5[(first >>> 16) & 255] ^ crcTable4[first >>> 24]
      ^ crcTable3[second & 255] ^ crcTable2[(second >>> 8) & 255]
      ^ crcTable1[(second >>> 16) & 255] ^ crcTable0[second >>> 24]
  }
  for (; offset < bytes.length; offset++) crc = crcTable[(crc ^ bytes[offset]) & 255] ^ (crc >>> 8)
  return (crc ^ 0xffffffff) >>> 0
}
function dimensions(width, height) {
  if (!Number.isInteger(width) || !Number.isInteger(height) || width < 1 || width > 7680 || height < 1 || height > 4320) throw new Error('RDP 图形尺寸无效')
}
function region(surface, left, top, right, bottom) {
  if (left >= right || top >= bottom || right > surface.width || bottom > surface.height) throw new Error('RDP 图形区域越界')
}
class Reader {
  constructor(bytes) { this.bytes = bytes; this.view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength); this.offset = 0 }
  take(length) {
    if (!Number.isSafeInteger(length) || length < 0 || length > this.bytes.length - this.offset) throw new Error('RDP 图形指令不完整')
    const value = this.bytes.subarray(this.offset, this.offset + length); this.offset += length; return value
  }
  u32() { const offset = this.offset; this.take(4); return this.view.getUint32(offset) }
  finish() { if (this.offset !== this.bytes.length) throw new Error('RDP 图形指令含多余数据') }
}

// RDP6 planar: alpha, red/Y, green/Co, blue/Cg planes. RLE rows after the first
// carry signed deltas modulo 256. GFX uses top-down scanlines (no bitmap flip).
export function decodePlanar(bytes, width, height, pixelFormat = 0x20) {
  dimensions(width, height)
  if (!bytes.length) throw new Error('RDP Planar 数据不完整')
  const header = bytes[0], loss = header & 7, subsampled = Boolean(header & 8), rle = Boolean(header & 16), alpha = !(header & 32)
  if (header & 0xc0 || (subsampled && !loss)) throw new Error('RDP Planar 格式错误')
  let offset = 1
  const plane = (w, h) => {
    const data = new Uint8Array(w * h)
    if (!rle) {
      if (data.length > bytes.length - offset) throw new Error('RDP Planar 平面不完整')
      data.set(bytes.subarray(offset, offset + data.length)); offset += data.length; return data
    }
    for (let y = 0; y < h; y++) {
      let x = 0, pixel = 0
      while (x < w) {
        if (offset >= bytes.length) throw new Error('RDP Planar RLE 不完整')
        const control = bytes[offset++]
        let run = control & 15, raw = control >>> 4
        if (run === 1) { run = raw + 16; raw = 0 } else if (run === 2) { run = raw + 32; raw = 0 }
        if (!run && !raw || raw + run > w - x || raw > bytes.length - offset) throw new Error('RDP Planar RLE 长度无效')
        for (let n = 0; n < raw; n++, x++) {
          const value = bytes[offset++]
          pixel = y ? value & 1 ? -((value >>> 1) + 1) : value >>> 1 : value
          data[y * w + x] = (y ? data[(y - 1) * w + x] : 0) + pixel
        }
        for (let n = 0; n < run; n++, x++) data[y * w + x] = (y ? data[(y - 1) * w + x] : 0) + pixel
      }
    }
    return data
  }
  const a = alpha ? plane(width, height) : null
  const first = plane(width, height)
  const cw = subsampled ? Math.ceil(width / 2) : width, ch = subsampled ? Math.ceil(height / 2) : height
  const second = plane(cw, ch), third = plane(cw, ch)
  if (offset !== bytes.length && !(offset + 1 === bytes.length && !rle)) throw new Error('RDP Planar 数据长度错误')
  const output = new Uint8ClampedArray(width * height * 4)
  for (let y = 0; y < height; y++) for (let x = 0; x < width; x++) {
    const i = y * width + x, c = subsampled ? Math.floor(y / 2) * cw + Math.floor(x / 2) : i
    if (loss) {
      const co = (second[c] << (loss - 1) << 24) >> 24, cg = (third[c] << (loss - 1) << 24) >> 24
      const t = first[i] - cg
      output[i * 4] = t - co; output[i * 4 + 1] = first[i] + cg; output[i * 4 + 2] = t + co
    } else { output[i * 4] = first[i]; output[i * 4 + 1] = second[c]; output[i * 4 + 2] = third[c] }
    output[i * 4 + 3] = a && pixelFormat === 0x21 ? a[i] : 255
  }
  return output
}

export function parseAvc420(bytes, surface) {
  if (bytes.length < 4) throw new Error('RDP AVC420 元信息不完整')
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength), count = view.getUint32(0, true)
  if (count > 65536 || 4 + count * 10 >= bytes.length) throw new Error('RDP AVC420 区域数量错误')
  const rectangles = []
  for (let i = 0; i < count; i++) {
    const offset = 4 + i * 8
    const rect = [view.getUint16(offset, true), view.getUint16(offset + 2, true), view.getUint16(offset + 4, true), view.getUint16(offset + 6, true)]
    region(surface, ...rect); rectangles.push(rect)
  }
  return { rectangles, bytes: bytes.subarray(4 + count * 10) }
}
function annexUnits(bytes) {
  const starts = []
  for (let i = 0; i + 3 < bytes.length; i++) {
    if (bytes[i] || bytes[i + 1]) continue
    if (bytes[i + 2] === 1) { starts.push(i + 3); i += 2 }
    else if (bytes[i + 2] === 0 && bytes[i + 3] === 1) { starts.push(i + 4); i += 3 }
  }
  return starts
}

/** Persistent decoder: flush() is deliberately absent between dependent AVC updates. */
export class WebCodecsAvcDecoder {
  constructor(allocatePixels = size => new Uint8Array(size)) {
    this.decoder = null; this.codec = null; this.pending = null; this.timestamp = 0; this.closed = false; this.decodedFrames = 0; this.acceleration = 'no-preference'
    this.allocatePixels = allocatePixels; this.cropSupported = true
  }
  async decode(bytes, width, height, rectangles = null) {
    if (this.closed) throw new Error('RDP AVC 解码器已关闭')
    if (!globalThis.VideoDecoder || !globalThis.EncodedVideoChunk) throw new Error('当前浏览器环境不支持 RDP AVC420 WebCodecs，请使用支持的安全连接浏览器')
    const starts = annexUnits(bytes)
    const sps = starts.find(offset => (bytes[offset] & 31) === 7)
    const key = starts.some(offset => (bytes[offset] & 31) === 5)
    if (!starts.length) throw new Error('RDP AVC420 缺少 Annex B 起始码')
    const codec = sps !== undefined && sps + 3 < bytes.length
      ? 'avc1.' + [...bytes.subarray(sps + 1, sps + 4)].map(n => n.toString(16).padStart(2, '0')).join('') : this.codec
    if (!codec) throw new Error('RDP AVC420 缺少初始 SPS')
    if (!this.decoder || codec !== this.codec) {
      if (!key) throw new Error('RDP AVC420 解码初始化需要关键帧')
      if (this.decoder && this.decoder.state !== 'closed') this.decoder.close()
      this.acceleration = 'no-preference'; this.decodedFrames = 0
      const configuration = { codec, optimizeForLatency: true, hardwareAcceleration: this.acceleration }
      if (!(await VideoDecoder.isConfigSupported(configuration)).supported) throw new Error('当前浏览器不支持 RDP AVC420 编码配置')
      this.decoder = new VideoDecoder({ output: frame => this.output(frame), error: error => this.decoderError(error) })
      this.decoder.configure(configuration); this.codec = codec
    }
    if (this.pending) throw new Error('RDP AVC420 解码并发错误')
    const timestamp = ++this.timestamp
    const result = new Promise((resolve, reject) => {
      const timer = setTimeout(() => this.reject(new Error('RDP AVC420 解码超时')), 10000)
      this.pending = { resolve, reject, timer, timestamp, width, height, key, bytes, rectangles }
    })
    try { this.decoder.decode(new EncodedVideoChunk({ type: key ? 'key' : 'delta', timestamp, data: bytes })) }
    catch (error) { this.reject(error) }
    return result
  }
  async output(frame) {
    const pending = this.pending
    try {
      if (!pending || frame.timestamp !== pending.timestamp) throw new Error('RDP AVC420 输出顺序错误')
      if (frame.displayWidth < pending.width || frame.displayHeight < pending.height || frame.displayWidth > 8192 || frame.displayHeight > 4352) throw new Error('RDP AVC420 输出尺寸错误')
      const full = { x: 0, y: 0, width: frame.displayWidth, height: frame.displayHeight }
      let crop = full
      if (this.cropSupported && pending.rectangles?.length) {
        let left = frame.displayWidth, top = frame.displayHeight, right = 0, bottom = 0
        for (const rectangle of pending.rectangles) {
          left = Math.min(left, rectangle[0]); top = Math.min(top, rectangle[1])
          right = Math.max(right, rectangle[2]); bottom = Math.max(bottom, rectangle[3])
        }
        left &= ~1; top &= ~1
        crop = { x: left, y: top, width: Math.min(frame.displayWidth, (right + 1) & ~1) - left,
          height: Math.min(frame.displayHeight, (bottom + 1) & ~1) - top }
      }
      let pixels, layout
      const copy = async rectangle => {
        const options = { format: 'RGBA', rect: rectangle }
        pixels = this.allocatePixels(frame.allocationSize(options))
        layout = await frame.copyTo(pixels, options)
      }
      try { await copy(crop) }
      catch (error) {
        if (!crop.x && !crop.y && crop.width === full.width && crop.height === full.height) throw error
        this.cropSupported = false; crop = full
        await copy(crop)
      }
      if (this.pending !== pending) return
      clearTimeout(pending.timer); this.pending = null; this.decodedFrames++
      pending.resolve({ pixels, width: frame.displayWidth, height: frame.displayHeight, crop, stride: layout[0].stride, offset: layout[0].offset })
    } catch (error) { this.reject(error) } finally { frame.close() }
  }
  async decoderError(error) {
    const pending = this.pending
    // Some drivers pass the capability probe but cannot decode the first actual
    // sample. A software retry is safe only before any reference frame exists.
    if (pending?.key && !this.decodedFrames && this.acceleration === 'no-preference' && !this.closed) {
      this.acceleration = 'prefer-software'
      const configuration = { codec: this.codec, optimizeForLatency: true, hardwareAcceleration: this.acceleration }
      try {
        if (!(await VideoDecoder.isConfigSupported(configuration)).supported) throw error
        if (this.closed || this.pending !== pending) return
        if (this.decoder && this.decoder.state !== 'closed') this.decoder.close()
        this.decoder = new VideoDecoder({ output: frame => this.output(frame), error: failure => this.decoderError(failure) })
        this.decoder.configure(configuration)
        this.decoder.decode(new EncodedVideoChunk({ type: 'key', timestamp: pending.timestamp, data: pending.bytes }))
        return
      } catch (failure) { error = failure }
    }
    this.reject(new Error(`RDP AVC420 解码失败: ${error.message || error}`))
  }
  reject(error) { if (this.pending) { clearTimeout(this.pending.timer); this.pending.reject(error); this.pending = null } }
  close() { this.closed = true; this.reject(new Error('RDP AVC420 解码器已关闭')); if (this.decoder && this.decoder.state !== 'closed') this.decoder.close(); this.decoder = null }
}

/** Shared by the Worker and deterministic fixture tests; all graphics state is local to a session. */
export class RdpFrameDecoder {
  constructor({ createAvcDecoder = null, createCanvas = null } = {}) {
    this.createCanvas = createCanvas; this.presentationCanvas = null
    this.createAvcDecoder = createAvcDecoder || (() => new WebCodecsAvcDecoder(size => this.allocateAvcPixels(size))); this.sequence = 0n; this.timestamp = 0n
    this.width = 0; this.height = 0; this.surfaces = new Map(); this.cache = new Map(); this.mappings = new Map(); this.decoders = new Map()
    this.allocated = 0; this.cacheBytes = 0; this.cursor = null; this.mouseX = 0; this.mouseY = 0; this.activeFrame = null; this.totalFramesDecoded = 0; this.ended = false
    this.dirty = null; this.presentationPixels = null; this.cursorVersion = 0; this.avcPixels = null
  }
  resize(width, height) { dimensions(width, height); this.width = width; this.height = height; this.invalidate() }
  surface(id) { const value = this.surfaces.get(id); if (!value) throw new Error('RDP 引用了不存在的图形表面'); return value }
  reserve(bytes) { if (bytes < 0 || this.allocated + this.cacheBytes + bytes > MAX_ALLOCATED) throw new Error('RDP 图形状态超过内存上限') }
  allocateAvcPixels(size) {
    if (!Number.isSafeInteger(size) || size < 0) throw new Error('RDP AVC420 像素缓冲长度错误')
    if (!this.avcPixels || this.avcPixels.length < size) {
      const growth = size - (this.avcPixels?.length || 0)
      this.reserve(growth)
      this.avcPixels = new Uint8Array(size); this.allocated += growth
    }
    return this.avcPixels
  }
  clearGraphics() {
    for (const decoder of this.decoders.values()) decoder.close()
    this.decoders.clear(); this.surfaces.clear(); this.cache.clear(); this.mappings.clear(); this.allocated = 0; this.cacheBytes = 0
    this.presentationPixels = null; this.dirty = null; this.avcPixels = null; this.presentationCanvas = null
  }
  async consume(buffer) {
    if (!(buffer instanceof ArrayBuffer) || buffer.byteLength < 32) throw new Error('RDP 审计记录不完整')
    const header = new DataView(buffer), length = header.getUint32(24), sequence = header.getBigUint64(8), timestamp = header.getBigUint64(16)
    if (header.getUint32(0) !== MAGIC || header.getUint8(4) !== 1 || header.getUint16(6) !== 0 || length > MAX_PAYLOAD || length + 32 !== buffer.byteLength) throw new Error('RDP 审计记录格式错误')
    if (this.ended) throw new Error('RDP 会话结束后仍收到记录')
    if (sequence !== this.sequence + 1n || timestamp < this.timestamp) throw new Error('RDP 增量记录顺序错误')
    if (recordCrc(new Uint8Array(buffer)) !== header.getUint32(28)) throw new Error('RDP 审计记录校验失败')
    const type = header.getUint8(5), payload = new Uint8Array(buffer, 32)
    if (!this.width && type !== 1) throw new Error('RDP 缺少初始状态')
    this.sequence = sequence; this.timestamp = timestamp
    if (type === 1) {
      if (sequence !== 1n || length !== 8) throw new Error('RDP 初始状态错误')
      this.resize(header.getUint32(32), header.getUint32(36)); return { resize: true }
    }
    if (type === 2) return this.command(payload)
    if (type === 3) {
      if (length !== 4) throw new Error('RDP 帧提交错误')
      const frameId = header.getUint32(32)
      if (this.activeFrame === null || frameId !== this.activeFrame) throw new Error('RDP 帧边界不匹配')
      this.activeFrame = null; this.totalFramesDecoded++
      return { frame: true, ack: { frameId, totalFramesDecoded: this.totalFramesDecoded } }
    }
    if (type === 4 || type === 6) {
      if (!length || length > 1024 * 1024) throw new Error('RDP 输入元信息长度错误')
      try { JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(payload)) } catch { throw new Error('RDP 输入元信息格式错误') }
      return {}
    }
    if (type === 5) {
      if (length || this.activeFrame !== null) throw new Error('RDP 会话结束时存在未提交帧')
      this.ended = true; return {}
    }
    throw new Error('RDP 审计记录类型不受支持')
  }
  async command(bytes) {
    const r = new Reader(bytes), opcode = r.u32()
    let repaint = [1, 3, 4, 5, 6, 7, 9, 12, 13].includes(opcode)
    if (opcode === 1) {
      const width = r.u32(), height = r.u32(); r.finish(); this.resize(width, height)
      for (const decoder of this.decoders.values()) decoder.close()
      this.decoders.clear()
      for (const surface of this.surfaces.values()) {
        surface.pixels.fill(255)
        if (surface.canvas) { const ctx = surface.canvas.getContext('2d'); ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, surface.width, surface.height) }
      }
    } else if (opcode === 2) {
      const id = r.u32(), width = r.u32(), height = r.u32(), format = r.u32(); r.finish(); dimensions(width, height)
      if (id > 65535 || this.surfaces.has(id) || this.surfaces.size >= 256 || (format !== 0x20 && format !== 0x21)) throw new Error('RDP 图形表面创建错误')
      const size = width * height * 4; this.reserve(size)
      const pixels = new Uint8ClampedArray(size); pixels.fill(255)
      this.surfaces.set(id, { id, width, height, format, pixels }); this.allocated += size
    } else if (opcode === 3) {
      const id = r.u32(); r.finish(); const surface = this.surface(id)
      this.allocated -= surface.pixels.length * (surface.canvas ? 2 : 1); this.surfaces.delete(id); this.mappings.delete(id)
      this.deleteDecoders(id); this.invalidate()
    } else if (opcode === 4) {
      const id = r.u32(), x = r.u32(), y = r.u32(), tw = r.u32(), th = r.u32(); r.finish(); const surface = this.surface(id)
      const width = tw || surface.width, height = th || surface.height; dimensions(width, height)
      if (Boolean(tw) !== Boolean(th) || x > 7680 || y > 4320) throw new Error('RDP 表面映射越界')
      this.mappings.delete(id); this.mappings.set(id, { x, y, width, height })
      this.invalidate()
    } else if (opcode === 5) {
      const id = r.u32(), codec = r.u32(), context = r.u32(), format = r.u32()
      const left = r.u32(), top = r.u32(), right = r.u32(), bottom = r.u32(), width = r.u32(), height = r.u32(), length = r.u32()
      const data = r.take(length); r.finish(); const surface = this.surface(id)
      if (format !== 0x20 && format !== 0x21) throw new Error('RDP 图形像素格式不受支持')
      region(surface, left, top, right, bottom)
      if (width !== right - left || height !== bottom - top) throw new Error('RDP 图形矩形尺寸错误')
      if (codec === 0) {
        if (data.length !== width * height * 4) throw new Error('RDP 原始位图长度错误')
        const alpha = format === 0x21 && surface.format === 0x21
        if (surface.canvas) {
          const pixels = new Uint8ClampedArray(data.length)
          for (let i = 0; i < pixels.length; i += 4) {
            pixels[i] = data[i + 2]; pixels[i + 1] = data[i + 1]; pixels[i + 2] = data[i]
            pixels[i + 3] = alpha ? data[i + 3] : 255
          }
          this.blit(surface, left, top, { width, height, pixels })
        } else if (LITTLE_ENDIAN && data.byteOffset % 4 === 0) {
          const sourceWords = new Uint32Array(data.buffer, data.byteOffset, data.byteLength / 4)
          const targetWords = new Uint32Array(surface.pixels.buffer)
          for (let row = 0; row < height; row++) {
            const sourceStart = row * width, targetStart = (top + row) * surface.width + left
            for (let column = 0; column < width; column++) {
              const word = sourceWords[sourceStart + column]
              targetWords[targetStart + column] = ((word & 255) << 16) | (word & 0x0000ff00)
                | ((word >>> 16) & 255) | (alpha ? word & 0xff000000 : 0xff000000)
            }
          }
        } else {
          for (let row = 0; row < height; row++) for (let column = 0; column < width; column++) {
            const source = (row * width + column) * 4, target = ((top + row) * surface.width + left + column) * 4
            surface.pixels[target] = data[source + 2]; surface.pixels[target + 1] = data[source + 1]
            surface.pixels[target + 2] = data[source]; surface.pixels[target + 3] = alpha ? data[source + 3] : 255
          }
        }
        this.damageSurface(surface, left, top, right, bottom)
      } else if (codec === 10) {
        const decoded = decodePlanar(data, width, height, surface.format)
        this.blit(surface, left, top, { width, height, pixels: decoded })
      } else if (codec === 11) {
        const update = parseAvc420(data, surface), key = `${id}:${context}`
        if (!this.decoders.has(key)) { if (this.decoders.size >= 256) throw new Error('RDP AVC 上下文过多'); this.decoders.set(key, this.createAvcDecoder()) }
        const image = await this.decoders.get(key).decode(update.bytes, surface.width, surface.height, update.rectangles)
        const crop = image.crop || { x: 0, y: 0, width: image.width, height: image.height }
        const stride = image.stride || image.width * 4, offset = image.offset || 0
        if (image.width < surface.width || image.height < surface.height
          || ![crop.x, crop.y, crop.width, crop.height, stride, offset].every(Number.isSafeInteger)
          || crop.x < 0 || crop.y < 0 || crop.width <= 0 || crop.height <= 0 || offset < 0
          || crop.x + crop.width > image.width || crop.y + crop.height > image.height
          || stride < crop.width * 4 || offset + (crop.height - 1) * stride + crop.width * 4 > image.pixels.length) throw new Error('RDP AVC420 解码像素长度错误')
        for (const [x0, y0, x1, y1] of update.rectangles) {
          if (x0 < crop.x || y0 < crop.y || x1 > crop.x + crop.width || y1 > crop.y + crop.height) throw new Error('RDP AVC420 解码区域不完整')
        }
        for (const [x0, y0, x1, y1] of update.rectangles) {
          if (surface.canvas) {
            const width = x1 - x0, height = y1 - y0, pixels = new Uint8ClampedArray(width * height * 4)
            for (let y = y0; y < y1; y++) {
              const source = offset + (y - crop.y) * stride + (x0 - crop.x) * 4
              pixels.set(image.pixels.subarray(source, source + width * 4), (y - y0) * width * 4)
            }
            this.blit(surface, x0, y0, { width, height, pixels })
          } else for (let y = y0; y < y1; y++) {
            const source = offset + (y - crop.y) * stride + (x0 - crop.x) * 4
            surface.pixels.set(image.pixels.subarray(source, source + (x1 - x0) * 4), (y * surface.width + x0) * 4)
          }
        }
        for (const rectangle of update.rectangles) this.damageSurface(surface, ...rectangle)
      } else throw new Error(`RDP 图形编码不受支持: ${codec}`)
    } else if (opcode === 6) {
      const id = r.u32(), color = r.u32(), count = r.u32(), surface = this.surface(id)
      if (!count || count > 65536) throw new Error('RDP 填充区域数量错误')
      const rgba = [(color >>> 8) & 255, (color >>> 16) & 255, color >>> 24, surface.format === 0x21 ? color & 255 : 255]
      const word = new Uint32Array(Uint8Array.from(rgba).buffer)[0], words = new Uint32Array(surface.pixels.buffer)
      for (let n = 0; n < count; n++) {
        const left = r.u32(), top = r.u32(), right = r.u32(), bottom = r.u32(); region(surface, left, top, right, bottom)
        if (surface.canvas) {
          const context = surface.canvas.getContext('2d')
          context.clearRect(left, top, right - left, bottom - top)
          context.fillStyle = `rgba(${rgba[0]},${rgba[1]},${rgba[2]},${rgba[3] / 255})`
          context.fillRect(left, top, right - left, bottom - top)
        } else for (let y = top; y < bottom; y++) words.fill(word, y * surface.width + left, y * surface.width + right)
        this.damageSurface(surface, left, top, right, bottom)
      }
      r.finish()
    } else if (opcode === 7) {
      const source = this.surface(r.u32()), target = this.surface(r.u32())
      const copy = this.capture(source, r.u32(), r.u32(), r.u32(), r.u32()), count = r.u32()
      if (!count || count > 65536) throw new Error('RDP 拷贝位置数量错误')
      for (let n = 0; n < count; n++) this.blit(target, r.u32(), r.u32(), copy)
      r.finish()
    } else if (opcode === 8) {
      const surface = this.surface(r.u32()), slot = r.u32(), copy = this.capture(surface, r.u32(), r.u32(), r.u32(), r.u32()); r.finish()
      const old = this.imageBytes(this.cache.get(slot))
      if (slot > 65535 || (!this.cache.has(slot) && this.cache.size >= 4096) || this.cacheBytes - old + this.imageBytes(copy) > MAX_CACHE) throw new Error('RDP 缓存超过上限')
      this.reserve(Math.max(0, this.imageBytes(copy) - old)); this.cache.set(slot, copy); this.cacheBytes += this.imageBytes(copy) - old
    } else if (opcode === 9) {
      const slot = r.u32(), target = this.surface(r.u32()), count = r.u32(), copy = this.cache.get(slot)
      if (!copy || !count || count > 65536) throw new Error('RDP 缓存拷贝参数错误')
      for (let n = 0; n < count; n++) this.blit(target, r.u32(), r.u32(), copy)
      r.finish()
    } else if (opcode === 10) {
      const slot = r.u32(); r.finish(); const old = this.cache.get(slot)
      if (!old) throw new Error('RDP 引用了不存在的缓存')
      this.cacheBytes -= this.imageBytes(old); this.cache.delete(slot)
    } else if (opcode === 11) {
      const id = r.u32(), context = r.u32(); r.finish(); this.surface(id); this.deleteDecoders(id, context)
    } else if (opcode === 12) {
      const width = r.u32(), height = r.u32(), hotX = r.u32(), hotY = r.u32(), length = r.u32(), data = r.take(length); r.finish()
      if (!width && !height && !length) this.cursor = null
      else {
        if (width < 1 || height < 1 || width > 512 || height > 512 || hotX >= width || hotY >= height || length !== width * height * 4) throw new Error('RDP 光标格式错误')
        const pixels = new Uint8ClampedArray(length)
        for (let i = 0; i < length; i += 4) { pixels[i] = data[i + 2]; pixels[i + 1] = data[i + 1]; pixels[i + 2] = data[i]; pixels[i + 3] = data[i + 3] }
        this.cursor = { width, height, hotX, hotY, pixels }
      }
      this.cursorVersion++
      repaint = true
    } else if (opcode === 13) {
      this.mouseX = r.u32(); this.mouseY = r.u32(); r.finish()
      if (this.mouseX >= this.width || this.mouseY >= this.height) throw new Error('RDP 光标位置越界')
      repaint = Boolean(this.cursor)
    } else if (opcode === 14) {
      const id = r.u32(); r.u32(); r.finish()
      if (this.activeFrame !== null) throw new Error('RDP 图形帧嵌套错误')
      this.activeFrame = id
    } else throw new Error(`RDP 图形指令不受支持: ${opcode}`)
    return { frame: repaint && this.activeFrame === null }
  }
  capture(surface, left, top, right, bottom) {
    region(surface, left, top, right, bottom)
    const width = right - left, height = bottom - top
    if (surface.canvas) {
      this.reserve(width * height * 4)
      const canvas = this.createCanvas(width, height)
      canvas.getContext('2d', { alpha: surface.format === 0x21 }).drawImage(surface.canvas, left, top, width, height, 0, 0, width, height)
      return { width, height, canvas, opaque: surface.format === 0x20 }
    }
    const pixels = new Uint8ClampedArray(width * height * 4)
    for (let y = 0; y < height; y++) pixels.set(surface.pixels.subarray(((top + y) * surface.width + left) * 4, ((top + y) * surface.width + right) * 4), y * width * 4)
    return { width, height, pixels }
  }
  blit(surface, x, y, source) {
    region(surface, x, y, x + source.width, y + source.height)
    if (surface.format === 0x21 && source.canvas) {
      source = { width: source.width, height: source.height,
        pixels: source.canvas.getContext('2d').getImageData(0, 0, source.width, source.height).data }
    }
    if (surface.canvas || source.canvas) {
      const canvas = this.surfaceCanvas(surface), context = canvas.getContext('2d')
      if (source.canvas && (surface.format !== 0x20 || source.opaque)) {
        context.clearRect(x, y, source.width, source.height)
        context.drawImage(source.canvas, x, y)
      } else {
        const pixels = source.pixels?.slice() || source.canvas.getContext('2d').getImageData(0, 0, source.width, source.height).data
        if (surface.format === 0x20) for (let i = 3; i < pixels.length; i += 4) pixels[i] = 255
        context.putImageData(new ImageData(pixels, source.width, source.height), x, y)
      }
      this.damageSurface(surface, x, y, x + source.width, y + source.height)
      return
    }
    for (let row = 0; row < source.height; row++) {
      const destination = ((y + row) * surface.width + x) * 4
      surface.pixels.set(source.pixels.subarray(row * source.width * 4, (row + 1) * source.width * 4), destination)
      if (surface.format === 0x20) for (let col = 0; col < source.width; col++) surface.pixels[destination + col * 4 + 3] = 255
    }
    this.damageSurface(surface, x, y, x + source.width, y + source.height)
  }
  imageBytes(image) { return image ? image.width * image.height * 4 : 0 }
  surfaceCanvas(surface) {
    if (surface.format === 0x21) {
      this.reserve(surface.pixels.length)
      const canvas = this.createCanvas(surface.width, surface.height)
      canvas.getContext('2d').putImageData(new ImageData(surface.pixels, surface.width, surface.height), 0, 0)
      return canvas
    }
    if (!surface.canvas) {
      if (!this.createCanvas) throw new Error('RDP Canvas表面不可用')
      this.reserve(surface.pixels.length)
      surface.canvas = this.createCanvas(surface.width, surface.height)
      const context = surface.canvas.getContext('2d', { alpha: surface.format === 0x21 })
      context.imageSmoothingEnabled = false
      context.putImageData(new ImageData(surface.pixels, surface.width, surface.height), 0, 0)
      this.allocated += surface.pixels.length
    }
    return surface.canvas
  }
  composeCanvas(includeCursor = false) {
    if (!this.presentationCanvas || this.presentationCanvas.width !== this.width || this.presentationCanvas.height !== this.height) {
      const previous = this.presentationCanvas ? this.presentationCanvas.width * this.presentationCanvas.height * 4 : 0
      const growth = this.width * this.height * 4 - previous
      if (growth > 0) this.reserve(growth)
      this.presentationCanvas = this.createCanvas(this.width, this.height); this.allocated += growth
    }
    const context = this.presentationCanvas.getContext('2d', { alpha: false })
    context.imageSmoothingEnabled = false; context.fillStyle = '#000'; context.fillRect(0, 0, this.width, this.height)
    const needsPixelComposition = (includeCursor && this.cursor) || [...this.mappings].some(([id, map]) => {
      const surface = this.surface(id)
      return surface.format === 0x21 || map.width !== surface.width || map.height !== surface.height
    })
    if (needsPixelComposition) {
      context.putImageData(new ImageData(this.pixelSnapshot(includeCursor), this.width, this.height), 0, 0)
      return this.presentationCanvas
    }
    for (const [id, map] of this.mappings) {
      const surface = this.surface(id), canvas = this.surfaceCanvas(surface)
      context.drawImage(canvas, 0, 0, surface.width, surface.height, map.x, map.y, map.width, map.height)
    }
    if (includeCursor && this.cursor) {
      const cursor = this.cursor, canvas = this.createCanvas(cursor.width, cursor.height)
      canvas.getContext('2d').putImageData(new ImageData(cursor.pixels, cursor.width, cursor.height), 0, 0)
      context.drawImage(canvas, this.mouseX - cursor.hotX, this.mouseY - cursor.hotY)
    }
    return this.presentationCanvas
  }
  deleteDecoders(id, context) {
    for (const [key, decoder] of this.decoders) if (context === undefined ? key.startsWith(`${id}:`) : key === `${id}:${context}`) { decoder.close(); this.decoders.delete(key) }
  }
  invalidate() { this.dirty = { x: 0, y: 0, width: this.width, height: this.height } }
  directSurface() {
    if (this.mappings.size !== 1) return null
    const [id, map] = this.mappings.entries().next().value, surface = this.surface(id)
    return surface.format === 0x20 && !map.x && !map.y && map.width === this.width && map.height === this.height
      && surface.width === this.width && surface.height === this.height ? surface : null
  }
  damageSurface(surface, left, top, right, bottom) {
    if (!this.mappings.has(surface.id)) return
    if (this.directSurface() !== surface) { this.invalidate(); return }
    const previous = this.dirty
    const x = previous ? Math.min(left, previous.x) : left, y = previous ? Math.min(top, previous.y) : top
    this.dirty = { x, y, width: Math.max(right, previous ? previous.x + previous.width : right) - x,
      height: Math.max(bottom, previous ? previous.y + previous.height : bottom) - y }
  }
  presentation() {
    if (!this.dirty) return null
    if (this.activeFrame !== null) throw new Error('RDP 图形帧尚未提交')
    const surface = this.directSurface()
    if (this.createCanvas && [...this.surfaces.values()].some(value => value.canvas)) {
      const canvas = surface ? this.surfaceCanvas(surface) : this.composeCanvas(false)
      if (!surface) this.invalidate()
      const rectangle = this.dirty; this.dirty = null
      return { ...rectangle, canvas }
    }
    if (!surface) this.invalidate()
    const rectangle = this.dirty, size = rectangle.width * rectangle.height * 4
    if (!this.presentationPixels || this.presentationPixels.length < size) this.presentationPixels = new Uint8ClampedArray(size)
    const pixels = this.presentationPixels.subarray(0, size)
    if (surface) {
      for (let row = 0; row < rectangle.height; row++) {
        const offset = ((rectangle.y + row) * surface.width + rectangle.x) * 4
        pixels.set(surface.pixels.subarray(offset, offset + rectangle.width * 4), row * rectangle.width * 4)
      }
    } else this.snapshot(false, pixels)
    this.dirty = null
    return { ...rectangle, pixels }
  }
  snapshot(includeCursor = true, target = null) { return this.pixelSnapshot(includeCursor, target) }
  pixelSnapshot(includeCursor = true, target = null) {
    const readbacks = new Map()
    const surfacePixels = surface => {
      if (!surface.canvas) return surface.pixels
      if (!readbacks.has(surface.id)) readbacks.set(surface.id, surface.canvas.getContext('2d').getImageData(0, 0, surface.width, surface.height).data)
      return readbacks.get(surface.id)
    }
    // Most desktops map one opaque surface 1:1. Native typed-array copies avoid
    // a JavaScript pixel loop over the full desktop for every displayed frame.
    const output = target || new Uint8ClampedArray(this.width * this.height * 4)
    let firstId = null
    if (this.mappings.size) {
      const [id, map] = this.mappings.entries().next().value, surface = this.surface(id)
      if (surface.format === 0x20 && !map.x && !map.y && map.width === this.width && map.height === this.height && surface.width === this.width && surface.height === this.height) {
        output.set(surfacePixels(surface)); firstId = id
      }
    }
    if (firstId === null) new Uint32Array(output.buffer, output.byteOffset, output.byteLength / 4).fill(OPAQUE_BLACK)
    for (const [id, map] of this.mappings) {
      if (id === firstId) continue
      const surface = this.surface(id)
      const clippedWidth = Math.max(0, Math.min(map.width, this.width - map.x)), clippedHeight = Math.max(0, Math.min(map.height, this.height - map.y))
      if (!clippedWidth || !clippedHeight) continue
      if (surface.format === 0x20 && map.width === surface.width && map.height === surface.height) {
        for (let y = 0; y < clippedHeight; y++) output.set(surfacePixels(surface).subarray(y * surface.width * 4, (y * surface.width + clippedWidth) * 4), ((map.y + y) * this.width + map.x) * 4)
        continue
      }
      for (let y = 0; y < clippedHeight; y++) for (let x = 0; x < clippedWidth; x++) {
        const source = (Math.floor(y * surface.height / map.height) * surface.width + Math.floor(x * surface.width / map.width)) * 4
        const target = ((map.y + y) * this.width + map.x + x) * 4
        this.composite(output, target, surfacePixels(surface), source)
      }
    }
    if (includeCursor && this.cursor) {
      const cursor = this.cursor
      for (let y = 0; y < cursor.height; y++) for (let x = 0; x < cursor.width; x++) {
        const dx = this.mouseX - cursor.hotX + x, dy = this.mouseY - cursor.hotY + y
        if (dx >= 0 && dy >= 0 && dx < this.width && dy < this.height) this.composite(output, (dy * this.width + dx) * 4, cursor.pixels, (y * cursor.width + x) * 4)
      }
    }
    return output
  }
  composite(target, dst, source, src) {
    const alpha = source[src + 3]
    if (alpha === 255) { target[dst] = source[src]; target[dst + 1] = source[src + 1]; target[dst + 2] = source[src + 2] }
    else if (alpha) for (let c = 0; c < 3; c++) target[dst + c] = Math.round((source[src + c] * alpha + target[dst + c] * (255 - alpha)) / 255)
    target[dst + 3] = 255
  }
  close() { this.clearGraphics(); this.ended = true }
}
