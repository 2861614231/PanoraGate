const HEADER_SIZE = 32
const MAX_PAYLOAD = 128 * 1024 * 1024

function recordLength(bytes, offset) {
  const header = new DataView(bytes.buffer, bytes.byteOffset + offset, HEADER_SIZE)
  const length = header.getUint32(24)
  if (header.getUint32(0) !== 0x534d5247 || header.getUint8(4) !== 1 || header.getUint16(6) !== 0 || length > MAX_PAYLOAD) {
    throw new Error('RDP 审计记录格式错误')
  }
  return HEADER_SIZE + length
}

// WebSocket messages carry consecutive pieces of the unchanged SMRG byte stream.
// Emit a record only when complete; CRC, sequence and frame checks stay in the decoder.
export class RdpRecordAssembler {
  constructor() {
    this.header = new Uint8Array(HEADER_SIZE)
    this.headerBytes = 0
    this.record = null
    this.recordBytes = 0
    this.closed = false
  }

  get bufferedBytes() { return this.record ? this.record.byteLength : this.headerBytes }

  *consume(buffer) {
    if (this.closed) throw new Error('RDP 图形记录接收已关闭')
    if (!(buffer instanceof ArrayBuffer)) throw new Error('RDP 审计记录格式错误')
    const bytes = new Uint8Array(buffer)
    let offset = 0
    while (offset < bytes.length) {
      if (!this.record) {
        if (!this.headerBytes && bytes.length - offset >= HEADER_SIZE) {
          const length = recordLength(bytes, offset)
          if (length <= bytes.length - offset) {
            const packet = offset === 0 && length === bytes.length ? buffer : buffer.slice(offset, offset + length)
            offset += length
            yield packet
            continue
          }
        }
        const copied = Math.min(HEADER_SIZE - this.headerBytes, bytes.length - offset)
        this.header.set(bytes.subarray(offset, offset + copied), this.headerBytes)
        offset += copied
        this.headerBytes += copied
        if (this.headerBytes < HEADER_SIZE) break
        this.record = new Uint8Array(recordLength(this.header, 0))
        this.record.set(this.header)
        this.recordBytes = HEADER_SIZE
        this.headerBytes = 0
      }
      const copied = Math.min(this.record.length - this.recordBytes, bytes.length - offset)
      this.record.set(bytes.subarray(offset, offset + copied), this.recordBytes)
      offset += copied
      this.recordBytes += copied
      if (this.recordBytes === this.record.length) {
        const packet = this.record.buffer
        this.record = null
        this.recordBytes = 0
        yield packet
      }
    }
  }

  close() {
    this.closed = true
    this.record = null
    this.recordBytes = 0
    this.headerBytes = 0
  }
}
