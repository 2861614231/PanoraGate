import { test } from 'node:test'
import assert from 'node:assert/strict'
import { rectangle, recordingHeader } from '../src/utils/desktopPackets.mjs'
function packet() { const result = new ArrayBuffer(35), v = new DataView(result);v.setUint32(0,0x534d5244);v.setUint8(4,1);v.setUint8(5,2);v.setUint16(6,3);v.setInt32(20,1280);v.setInt32(24,720);v.setInt32(28,3);return result }
test('decodes a bounded JPEG full desktop packet', () => { const r=rectangle(packet(),1280,720);assert.equal(r.width,1280);assert.equal(r.image.size,3);assert.equal(r.keyframe,true) })
test('rejects invalid length, geometry, image format and truncated headers', () => { for (const [offset,value] of [[0,1],[20,1281],[24,-1],[28,4]]) { const p=packet();new DataView(p).setInt32(offset,value);assert.throws(()=>rectangle(p,1280,720)) }; const p=packet();new DataView(p).setUint16(6,5);assert.throws(()=>rectangle(p,1280,720));assert.throws(()=>rectangle(new ArrayBuffer(10),1280,720)) })
test('requires a complete supported recording header', () => {const b=new ArrayBuffer(24),v=new DataView(b);v.setUint32(0,0x534d5252);v.setUint32(4,1);v.setInt32(8,1280);v.setInt32(12,720);assert.deepEqual(recordingHeader(b),{width:1280,height:720});v.setInt32(8,99999);assert.throws(()=>recordingHeader(b));assert.throws(()=>recordingHeader(new ArrayBuffer(0)))})
