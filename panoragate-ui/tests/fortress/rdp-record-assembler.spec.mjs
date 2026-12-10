import assert from 'node:assert/strict'
import { test } from 'node:test'
import { RdpRecordAssembler } from '../../src/utils/rdpRecordAssembler.js'
import { RdpFrameDecoder, recordCrc } from '../../src/utils/rdpFrameDecoder.js'

function ints(...values) {
  const bytes = Buffer.alloc(values.length * 4)
  values.forEach((value, i) => bytes.writeUInt32BE(value >>> 0, i * 4))
  return bytes
}
function packet(type, sequence, payload = Buffer.alloc(0)) {
  const bytes = Buffer.alloc(32 + payload.length)
  bytes.writeUInt32BE(0x534d5247)
  bytes[4] = 1; bytes[5] = type
  bytes.writeBigUInt64BE(BigInt(sequence), 8)
  bytes.writeBigUInt64BE(BigInt(sequence * 1000), 16)
  bytes.writeUInt32BE(payload.length, 24)
  payload.copy(bytes, 32)
  bytes.writeUInt32BE(recordCrc(bytes), 28)
  return bytes
}
function buffer(bytes) { return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) }

test('reassembles headers and bodies across arbitrary message boundaries, including multiple records', () => {
  const expected = [packet(1, 1, ints(2, 2)), packet(4, 2, Buffer.from('{"type":"mouse"}')), packet(5, 3)]
  const stream = Buffer.concat(expected)
  for (const chunkSize of [1, 7, 31, 32, 33, 55, 32768]) {
    const assembler = new RdpRecordAssembler(), received = []
    for (let i = 0; i < stream.length; i += chunkSize) {
      received.push(...[...assembler.consume(buffer(stream.subarray(i, i + chunkSize)))].map(item => Buffer.from(item)))
    }
    assert.deepEqual(received, expected)
    assert.equal(assembler.bufferedBytes, 0)
    assembler.close()
  }
})

test('keeps the existing complete-record path without copying and does not emit incomplete data', () => {
  const assembler = new RdpRecordAssembler()
  const first = buffer(packet(1, 1, ints(1, 1)))
  assert.equal([...assembler.consume(first)][0], first)
  const next = packet(4, 2, Buffer.from('{}'))
  assert.deepEqual([...assembler.consume(buffer(next.subarray(0, 5)))], [])
  assert.equal(assembler.bufferedBytes, 5)
  assert.deepEqual([...assembler.consume(buffer(next.subarray(5, 32)))], [])
  assert.equal(assembler.bufferedBytes, next.length)
  assert.deepEqual([...assembler.consume(buffer(next.subarray(32)))].map(item => Buffer.from(item)), [next])
  assembler.close()
  assert.equal(assembler.bufferedBytes, 0)
  assert.throws(() => [...assembler.consume(first)], /接收已关闭/)
})

test('rejects malformed and oversized headers before allocating the advertised payload', () => {
  for (const mutation of [bytes => bytes.writeUInt32BE(0, 0), bytes => { bytes[4] = 2 }, bytes => { bytes[6] = 1 }, bytes => bytes.writeUInt32BE(128 * 1024 * 1024 + 1, 24)]) {
    const assembler = new RdpRecordAssembler(), header = packet(5, 1)
    mutation(header)
    assert.throws(() => [...assembler.consume(buffer(header))], /格式错误/)
    assert.equal(assembler.record, null)
  }
})

test('1920x1080 RAW record survives 32KiB messages and acknowledges only the complete frame', async () => {
  const width = 1920, height = 1080, pixels = Buffer.alloc(width * height * 4)
  for (let i = 0; i < pixels.length; i += 4) pixels[i + 2] = 255
  const records = [packet(1, 1, ints(width, height)), packet(2, 2, ints(2, 7, width, height, 0x20)),
    packet(2, 3, ints(4, 7, 0, 0, 0, 0)), packet(2, 4, ints(14, 91, 0)),
    packet(2, 5, Buffer.concat([ints(5, 7, 0, 0, 0x20, 0, 0, width, height, width, height, pixels.length), pixels]))]
  const assembler = new RdpRecordAssembler(), decoder = new RdpFrameDecoder(), acks = []
  for (const record of records) for (let at = 0; at < record.length; at += 32768) {
    for (const full of assembler.consume(buffer(record.subarray(at, at + 32768)))) {
      const result = await decoder.consume(full)
      if (result.ack) acks.push(result.ack)
    }
  }
  assert.deepEqual(acks, [])
  assert.equal(assembler.bufferedBytes, 0)
  assert.deepEqual([...decoder.snapshot().subarray((540 * width + 960) * 4, (540 * width + 960) * 4 + 4)], [255, 0, 0, 255])
  const commit = packet(3, 6, ints(91))
  assert.deepEqual([...assembler.consume(buffer(commit.subarray(0, -1)))], [])
  assert.equal(decoder.totalFramesDecoded, 0)
  for (const full of assembler.consume(buffer(commit.subarray(-1)))) {
    const result = await decoder.consume(full)
    if (result.ack) acks.push(result.ack)
  }
  assert.deepEqual(acks, [{ frameId: 91, totalFramesDecoded: 1 }])
  assembler.close(); decoder.close()
})

test('chunking preserves decoder CRC and sequence failures with no frame acknowledgement', async () => {
  for (const corruption of ['crc', 'sequence']) {
    const assembler = new RdpRecordAssembler(), decoder = new RdpFrameDecoder()
    await decoder.consume(buffer(packet(1, 1, ints(1, 1))))
    const bytes = packet(4, corruption === 'sequence' ? 3 : 2, Buffer.from('{}'))
    if (corruption === 'crc') bytes[bytes.length - 1] ^= 1
    await assert.rejects(async () => {
      for (let at = 0; at < bytes.length; at += 3) {
        for (const full of assembler.consume(buffer(bytes.subarray(at, at + 3)))) await decoder.consume(full)
      }
    }, corruption === 'crc' ? /校验/ : /顺序/)
    assert.equal(decoder.totalFramesDecoded, 0)
    assembler.close(); decoder.close()
  }
})
