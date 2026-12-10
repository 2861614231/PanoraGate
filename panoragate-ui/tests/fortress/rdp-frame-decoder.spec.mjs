import assert from 'node:assert/strict'
import { test } from 'node:test'
import { RdpFrameDecoder, WebCodecsAvcDecoder, decodePlanar, parseAvc420, recordCrc } from '../../src/utils/rdpFrameDecoder.js'

export function ints(...values) { const bytes = Buffer.alloc(values.length * 4); values.forEach((value, i) => bytes.writeUInt32BE(value >>> 0, i * 4)); return bytes }
export function packet(type, sequence, payload = Buffer.alloc(0), timestamp = sequence * 1000) {
  const bytes = Buffer.alloc(32 + payload.length)
  bytes.writeUInt32BE(0x534d5247); bytes[4] = 1; bytes[5] = type; bytes.writeBigUInt64BE(BigInt(sequence), 8); bytes.writeBigUInt64BE(BigInt(timestamp), 16)
  bytes.writeUInt32BE(payload.length, 24); payload.copy(bytes, 32); bytes.writeUInt32BE(recordCrc(bytes), 28)
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength)
}
function fixture(options) {
  const decoder = new RdpFrameDecoder(options); let sequence = 0
  return { decoder, send: (type, payload) => decoder.consume(packet(type, ++sequence, payload)), command: (...values) => decoder.consume(packet(2, ++sequence, ints(...values))) }
}
function pixel(decoder, x, y) { return [...decoder.snapshot().slice((y * decoder.width + x) * 4, (y * decoder.width + x + 1) * 4)] }
async function initialized(options, width = 4, height = 3) {
  const f = fixture(options); await f.send(1, ints(width, height)); await f.command(1, width, height); await f.command(2, 7, width, height, 0x20); await f.command(4, 7, 0, 0, 0, 0); return f
}

test('SMRG reconstructs raw rectangles, overlap copies and caches, with matched frame acknowledgement', async () => {
  const { decoder, command, send } = await initialized()
  await command(14, 91, 0)
  await command(6, 7, 0x0000ff00, 1, 0, 0, 4, 3)
  await send(2, Buffer.concat([ints(5, 7, 0, 0, 0x20, 0, 0, 2, 1, 2, 1, 8), Buffer.from([255, 0, 0, 0, 0, 255, 0, 0])]))
  await command(7, 7, 7, 0, 0, 3, 1, 1, 1, 0)
  assert.deepEqual(pixel(decoder, 0, 0), [0, 0, 255, 255])
  assert.deepEqual(pixel(decoder, 1, 0), [0, 0, 255, 255])
  assert.deepEqual(pixel(decoder, 2, 0), [0, 255, 0, 255])
  assert.deepEqual(pixel(decoder, 3, 0), [255, 0, 0, 255])
  await command(8, 7, 2, 0, 0, 2, 1)
  await command(9, 2, 7, 1, 1, 2)
  assert.deepEqual(pixel(decoder, 1, 2), [0, 0, 255, 255])
  assert.deepEqual(await send(3, ints(91)), { frame: true, ack: { frameId: 91, totalFramesDecoded: 1 } })
  await command(10, 2)
  await assert.rejects(command(9, 2, 7, 1, 0, 1), /缓存拷贝/)
  decoder.close()
})

test('planar handles raw/RLE RGB, alpha, signed row deltas, subsampled YCoCg and padding', () => {
  assert.deepEqual([...decodePlanar(Uint8Array.from([0x20, 12, 34, 56, 0]), 1, 1)], [12, 34, 56, 255])
  assert.deepEqual([...decodePlanar(Uint8Array.from([0, 77, 12, 34, 56]), 1, 1, 0x21)], [12, 34, 56, 77])
  const rle = [0x30, 0x20, 10, 20, 0x20, 2, 1, 0x20, 30, 40, 0x20, 0, 4, 0x20, 50, 60, 0x20, 1, 0]
  assert.deepEqual([...decodePlanar(Uint8Array.from(rle), 2, 2)], [10, 30, 50, 255, 20, 40, 60, 255, 11, 30, 49, 255, 19, 42, 60, 255])
  assert.deepEqual([...decodePlanar(Uint8Array.from([0x29, 100, 100, 100, 100, 10, 20]), 2, 2)], Array(4).fill([70, 120, 90, 255]).flat())
  assert.throws(() => decodePlanar(Uint8Array.from([0x30, 0]), 1, 1), /RLE/)
  assert.throws(() => decodePlanar(Uint8Array.from([0x28]), 1, 1), /格式/)
})

test('planar and alpha cursor compose; metadata input cannot change the graphical cursor', async () => {
  const { decoder, command, send } = await initialized()
  await command(14, 1, 0)
  await send(2, Buffer.concat([ints(5, 7, 10, 0, 0x20, 1, 1, 2, 2, 1, 1, 4), Buffer.from([0x20, 255, 10, 20])]))
  await send(3, ints(1))
  assert.deepEqual(pixel(decoder, 1, 1), [255, 10, 20, 255])
  assert.equal((await send(2, Buffer.concat([ints(12, 1, 1, 0, 0, 4), Buffer.from([0, 0, 255, 128])]))).frame, true)
  await command(13, 1, 1)
  assert.deepEqual(pixel(decoder, 1, 1), [255, 5, 10, 255])
  await send(4, Buffer.from(JSON.stringify({ type: 'mouse', x: 2, y: 1 })))
  assert.deepEqual(pixel(decoder, 1, 1), [255, 5, 10, 255])
  await command(13, 2, 1)
  assert.deepEqual(pixel(decoder, 2, 1), [255, 127, 127, 255])
  assert.deepEqual(pixel(decoder, 1, 1), [255, 10, 20, 255])
  decoder.close()
})

test('AVC420 retains context state, updates only metadata regions and disposes context explicitly', async () => {
  let created = 0, calls = 0, closed = 0
  const f = await initialized({ createAvcDecoder: () => { created++; return { async decode(bytes, width, height) {
    assert.deepEqual([...bytes], [0, 0, 0, 1, 0x65]); calls++
    const pixels = new Uint8ClampedArray(width * height * 4); for (let i = 0; i < pixels.length; i += 4) pixels.set([0, 255, 0, 255], i)
    return { pixels, width, height }
  }, close() { closed++ } } } })
  const avc = Buffer.alloc(19); avc.writeUInt32LE(1); avc.writeUInt16LE(1, 4); avc.writeUInt16LE(1, 6); avc.writeUInt16LE(3, 8); avc.writeUInt16LE(2, 10); Buffer.from([0, 0, 0, 1, 0x65]).copy(avc, 14)
  for (let i = 1; i <= 2; i++) {
    await f.command(14, i, 0)
    await f.send(2, Buffer.concat([ints(5, 7, 11, 8, 0x20, 0, 0, 4, 3, 4, 3, avc.length), avc]))
    await f.send(3, ints(i))
  }
  assert.equal(created, 1); assert.equal(calls, 2)
  assert.deepEqual(pixel(f.decoder, 1, 1), [0, 255, 0, 255]); assert.deepEqual(pixel(f.decoder, 0, 1), [255, 255, 255, 255])
  await f.command(11, 7, 8); assert.equal(closed, 1)
  assert.throws(() => parseAvc420(Buffer.from([255, 255, 255, 255]), f.decoder.surface(7)), /数量/)
  f.decoder.close()
})

test('RESET preserves surfaces, clears pixel/codec state and clips scaled mappings to resized desktop', async () => {
  const { decoder, command } = await initialized()
  await command(6, 7, 0x0000ff00, 1, 0, 0, 4, 3)
  await command(1, 2, 2)
  assert.deepEqual(pixel(decoder, 1, 1), [255, 255, 255, 255])
  await command(4, 7, 1, 1, 2, 2)
  assert.deepEqual(pixel(decoder, 0, 0), [0, 0, 0, 255])
  assert.deepEqual(pixel(decoder, 1, 1), [255, 255, 255, 255])
  decoder.close()
})

test('invalid CRC, skipped sequence, timestamp reversal and post-END records fail explicitly', async () => {
  for (const kind of ['crc', 'sequence', 'time', 'end']) {
    const decoder = new RdpFrameDecoder(); await decoder.consume(packet(1, 1, ints(2, 2)))
    if (kind === 'crc') { const p = packet(4, 2, Buffer.from('{}')); new Uint8Array(p)[33] ^= 1; await assert.rejects(decoder.consume(p), /校验/) }
    if (kind === 'sequence') await assert.rejects(decoder.consume(packet(4, 3, Buffer.from('{}'))), /顺序/)
    if (kind === 'time') await assert.rejects(decoder.consume(packet(4, 2, Buffer.from('{}'), 0)), /顺序/)
    if (kind === 'end') { await decoder.consume(packet(5, 2)); await assert.rejects(decoder.consume(packet(5, 3)), /结束后/) }
    decoder.close()
  }
})

test('frame mismatch, nested frame and unknown codec cannot acknowledge incomplete graphics', async () => {
  const f = await initialized(); await f.command(14, 2, 0)
  await assert.rejects(f.send(3, ints(3)), /帧边界/)
  await assert.rejects(f.command(14, 3, 0), /嵌套/)
  await assert.rejects(f.send(2, Buffer.concat([ints(5, 7, 14, 0, 0x20, 0, 0, 1, 1, 1, 1, 0)])), /编码不受支持/)
  assert.equal(f.decoder.totalFramesDecoded, 0); f.decoder.close()
})

test('allocations, identifiers, bounds and trailing bytes are validated before rendering', async () => {
  const f = await initialized()
  await assert.rejects(f.command(2, 70000, 1, 1, 0x20), /创建/)
  await assert.rejects(f.command(2, 8, 7681, 1, 0x20), /尺寸/)
  await assert.rejects(f.command(6, 7, 0, 1, 0, 0, 20, 20), /越界/)
  await assert.rejects(f.command(13, 1, 1, 123), /多余/)
  f.decoder.close()
})

test('ARGB cache copied into XRGB remains opaque and does not expose older mapped pixels', async () => {
  const f = await initialized()
  await f.command(2, 8, 1, 1, 0x21)
  await f.send(2, Buffer.concat([ints(5, 8, 0, 0, 0x21, 0, 0, 1, 1, 1, 1, 4), Buffer.from([255, 0, 0, 0])]))
  await f.command(8, 8, 4, 0, 0, 1, 1)
  await f.command(9, 4, 7, 1, 0, 0)
  assert.deepEqual(pixel(f.decoder, 0, 0), [0, 0, 255, 255])
  f.decoder.close()
})

test('driver failure retries only the initial key in software; later delta failure is explicit', async () => {
  const originalDecoder = globalThis.VideoDecoder, originalChunk = globalThis.EncodedVideoChunk, configurations = []
  let failDelta = false
  class FixtureDecoder {
    static async isConfigSupported() { return { supported: true } }
    constructor(callbacks) { this.callbacks = callbacks; this.state = 'unconfigured' }
    configure(configuration) { this.state = 'configured'; this.configuration = configuration; configurations.push(configuration.hardwareAcceleration) }
    decode(chunk) {
      queueMicrotask(() => {
        if (this.configuration.hardwareAcceleration === 'no-preference' || failDelta) {
          this.state = 'closed'; this.callbacks.error(new Error('Driver decoding error')); return
        }
        this.callbacks.output({ timestamp: chunk.timestamp, displayWidth: 1, displayHeight: 1, allocationSize: () => 4,
          async copyTo(output) { output.set([0, 0, 255, 255]); return [{ offset: 0, stride: 4 }] }, close() {} })
      })
    }
    close() { if (this.state === 'closed') throw new Error('Already closed'); this.state = 'closed' }
  }
  globalThis.VideoDecoder = FixtureDecoder
  globalThis.EncodedVideoChunk = class { constructor(value) { Object.assign(this, value) } }
  const decoder = new WebCodecsAvcDecoder()
  try {
    const key = Uint8Array.from([0, 0, 1, 0x67, 0x42, 0xc0, 0x1e, 0, 0, 1, 0x65, 0])
    assert.deepEqual([...(await decoder.decode(key, 1, 1)).pixels], [0, 0, 255, 255])
    assert.deepEqual(configurations, ['no-preference', 'prefer-software'])
    await decoder.decode(Uint8Array.from([0, 0, 1, 0x61, 0]), 1, 1)
    failDelta = true
    await assert.rejects(decoder.decode(Uint8Array.from([0, 0, 1, 0x61, 0]), 1, 1), /解码失败/)
    assert.equal(configurations.length, 2)
    decoder.close()
  } finally { decoder.close(); globalThis.VideoDecoder = originalDecoder; globalThis.EncodedVideoChunk = originalChunk }
})
