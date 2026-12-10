import test from 'node:test'
import assert from 'node:assert/strict'
import { createDeflate, constants } from 'node:zlib'
import { VncFrameDecoder, recordCrc } from '../../src/utils/vncFrameDecoder.js'

function packet(type, sequence, payload = Buffer.alloc(0), timestamp = sequence) {
  const bytes = Buffer.alloc(32 + payload.length)
  bytes.writeUInt32BE(0x534d5641); bytes[4] = 1; bytes[5] = type
  bytes.writeBigUInt64BE(BigInt(sequence), 8); bytes.writeBigUInt64BE(BigInt(timestamp), 16)
  bytes.writeUInt32BE(payload.length, 24); payload.copy(bytes, 32)
  bytes.writeUInt32BE(recordCrc(bytes), 28)
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.length)
}
function rect(x, y, w, h, encoding, payload = Buffer.alloc(0)) {
  const head = Buffer.alloc(12)
  head.writeUInt16BE(x); head.writeUInt16BE(y, 2); head.writeUInt16BE(w, 4); head.writeUInt16BE(h, 6); head.writeInt32BE(encoding, 8)
  return Buffer.concat([head, payload])
}
const red = Buffer.from([0, 0, 255, 0]), blue = Buffer.from([255, 0, 0, 0])
const init = (w = 4, h = 4) => { const bytes = Buffer.alloc(8); bytes.writeUInt32BE(w); bytes.writeUInt32BE(h, 4); return bytes }
const repeat = (pixel, count) => Buffer.concat(Array(count).fill(pixel))
const pixel = (decoder, x, y) => [...decoder.pixels.subarray((y * decoder.width + x) * 4, (y * decoder.width + x + 1) * 4)]

test('Raw, overlapping CopyRect, RRE and Hextile retain exact pixels', () => {
  const d = new VncFrameDecoder(); let seq = 0
  const consume = (type, bytes) => d.consume(packet(type, ++seq, bytes))
  consume(1, init()); consume(2, rect(0, 0, 4, 4, 0, Buffer.concat([repeat(red, 4), repeat(blue, 12)])))
  consume(2, rect(0, 1, 4, 3, 1, Buffer.from([0, 0, 0, 0])))
  assert.deepEqual(pixel(d, 0, 1), [255, 0, 0, 255]); assert.deepEqual(pixel(d, 0, 2), [0, 0, 255, 255])
  consume(2, rect(0, 0, 4, 4, 2, Buffer.concat([Buffer.from([0, 0, 0, 1]), blue, red, Buffer.from([0, 1, 0, 1, 0, 2, 0, 2])])))
  assert.deepEqual(pixel(d, 1, 1), [255, 0, 0, 255]); assert.deepEqual(pixel(d, 0, 0), [0, 0, 255, 255])
  consume(2, rect(0, 0, 4, 4, 5, Buffer.concat([Buffer.from([14]), red, blue, Buffer.from([1, 0x11, 0x11])])))
  assert.deepEqual(pixel(d, 1, 1), [0, 0, 255, 255]); assert.deepEqual(pixel(d, 0, 0), [255, 0, 0, 255])
  assert.deepEqual(consume(3), { frame: true, ack: seq.toString() })
})

test('Zlib dictionary survives SYNC_FLUSH across rectangles and full output chunks', async () => {
  const zip = createDeflate(); const chunks = []; zip.on('data', chunk => chunks.push(chunk))
  const compressed = async bytes => { chunks.length = 0; zip.write(bytes); await new Promise((resolve, reject) => zip.flush(constants.Z_SYNC_FLUSH, err => err ? reject(err) : resolve())); return Buffer.concat(chunks) }
  try {
    const d = new VncFrameDecoder(); d.consume(packet(1, 1, init(128, 128)))
    for (let i = 0; i < 3; i++) {
      const data = await compressed(repeat(i % 2 ? red : blue, 128 * 128))
      const size = Buffer.alloc(4); size.writeUInt32BE(data.length)
      d.consume(packet(2, i + 2, rect(0, 0, 128, 128, 6, Buffer.concat([size, data]))))
      assert.deepEqual(pixel(d, 127, 127), i % 2 ? [255, 0, 0, 255] : [0, 0, 255, 255])
    }
  } finally { zip.destroy() }
})

test('dirty bounds cover changed destinations only; resize invalidates the whole framebuffer', () => {
  const d = new VncFrameDecoder(); let seq = 0
  const consume = (type, bytes) => d.consume(packet(type, ++seq, bytes))
  consume(1, init(16, 10)); consume(3)
  assert.deepEqual(d.takeDamage(), { x: 0, y: 0, width: 16, height: 10 })
  consume(2, rect(2, 3, 2, 2, 0, repeat(red, 4)))
  consume(2, rect(4, 2, 1, 2, 1, Buffer.from([0, 2, 0, 3])))
  consume(2, rect(15, 9, 0, 0, -232)) // PointerPos does not change the framebuffer.
  consume(3)
  assert.deepEqual(d.takeDamage(), { x: 2, y: 2, width: 3, height: 3 })
  assert.deepEqual(pixel(d, 4, 2), [255, 0, 0, 255])
  consume(2, rect(12, 8, 1, 1, 1, Buffer.from([0, 2, 0, 3]))); consume(3)
  assert.deepEqual(d.takeDamage(), { x: 12, y: 8, width: 1, height: 1 })
  consume(3); assert.equal(d.takeDamage(), null)
  consume(2, rect(0, 0, 6, 3, -223)); consume(3)
  assert.deepEqual(d.takeDamage(), { x: 0, y: 0, width: 6, height: 3 })
  assert.deepEqual(pixel(d, 0, 0), [0, 0, 0, 255])
})

test('cursor mask and hotspot update independently of framebuffer pixels and ACKs', () => {
  const d = new VncFrameDecoder(); let seq = 0
  const consume = (type, bytes) => d.consume(packet(type, ++seq, bytes))
  consume(1, init()); consume(3); d.takeDamage()
  consume(2, rect(1, 0, 2, 1, -239, Buffer.concat([blue, red, Buffer.from([0x80])])))
  const move = Buffer.from([5, 0, 0, 2, 0, 2])
  assert.deepEqual(consume(4, move), {}) // Do not publish a pending cursor shape before FRAME.
  assert.deepEqual(consume(3), { frame: true, ack: seq.toString() })
  assert.equal(d.takeDamage(), null)
  assert.deepEqual({ ...d.cursor, pixels: [...d.cursor.pixels] }, { width: 2, height: 1, hotX: 1, hotY: 0, pixels: [0, 0, 255, 255, 0, 0, 0, 0] })
  assert.deepEqual(consume(4, move), {})
  move[3] = 3
  assert.deepEqual(consume(4, move), { cursor: true })
  assert.equal(d.mouseX, 3); assert.equal(d.cursorVersion, 1); assert.equal(d.takeDamage(), null)
  assert.deepEqual(pixel(d, 2, 2), [0, 0, 0, 255])
  consume(2, rect(0, 0, 0, 0, -239)); consume(3)
  assert.equal(d.cursor, null); assert.equal(d.cursorVersion, 2)
})

test('checksum, sequence, timeline, dimensions and truncated pixels fail closed', () => {
  const d = new VncFrameDecoder(); d.consume(packet(1, 1, init()))
  assert.throws(() => d.consume(packet(3, 3)), /顺序/)
  const bad = packet(3, 2); new Uint8Array(bad)[28] ^= 1; assert.throws(() => d.consume(bad), /校验/)
  assert.throws(() => d.consume(packet(3, 2, Buffer.alloc(0), 0)), /顺序/)
  assert.throws(() => d.rectangle(rect(3, 0, 2, 1, 0, repeat(red, 2))), /越界/)
  assert.throws(() => d.rectangle(rect(0, 0, 2, 1, 0, red)), /不完整/)
  assert.throws(() => new VncFrameDecoder().consume(packet(1, 1, init(10000, 1))), /尺寸/)
})
