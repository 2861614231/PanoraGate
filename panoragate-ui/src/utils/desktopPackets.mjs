export function rectangle(buffer, desktopWidth, desktopHeight) {
  if (!(buffer instanceof ArrayBuffer) || buffer.byteLength < 32) throw new Error('桌面帧头不完整')
  const v = new DataView(buffer), flags = v.getUint16(6), x = v.getInt32(12), y = v.getInt32(16), width = v.getInt32(20), height = v.getInt32(24), length = v.getInt32(28)
  if (v.getUint32(0) !== 0x534d5244 || v.getUint8(4) !== 1 || v.getUint8(5) !== 2 || (flags & 14) !== 2 || length < 1 || length > 8388608 || length !== buffer.byteLength - 32 || x < 0 || y < 0 || width < 1 || height < 1 || x + width > desktopWidth || y + height > desktopHeight || ((flags & 1) && (x || y || width !== desktopWidth || height !== desktopHeight))) throw new Error('桌面帧格式或尺寸无效')
  return { x, y, width, height, keyframe: !!(flags & 1), image: new Blob([buffer.slice(32)], { type: 'image/jpeg' }) }
}
export function recordingHeader(buffer) {
  if (buffer.byteLength !== 24) throw new Error('录像头不完整')
  const v = new DataView(buffer), width = v.getInt32(8), height = v.getInt32(12)
  if (v.getUint32(0) !== 0x534d5252 || v.getUint32(4) !== 1 || width < 1 || height < 1 || width > 8192 || height > 8192) throw new Error('录像格式无效')
  return { width, height }
}
