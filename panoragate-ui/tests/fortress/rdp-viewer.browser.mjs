import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import http from 'node:http'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { recordCrc } from '../../src/utils/rdpFrameDecoder.js'
import { verifyMouseRelease } from './desktop-pointer-fixture.mjs'

// Actual Vue view, actual Worker and actual browser H.264 decoder; only the network is a fixture.
const root = fileURLToPath(new URL('../../../', import.meta.url)), ui = path.join(root, 'panoragate-ui')
const requireUi = createRequire(path.join(ui, 'package.json'))
const requireRuntime = createRequire(process.env.VT_NODE_MODULES ? path.join(process.env.VT_NODE_MODULES, 'package.json') : import.meta.url)
const { chromium } = requireRuntime('playwright'), { build } = createRequire(requireUi.resolve('vite/package.json'))('esbuild')
const { parse, compileScript, compileStyle } = requireUi('vue/compiler-sfc')
const output = path.join(root, 'target/rdp-viewer-verification'); await fs.mkdir(output, { recursive: true })
const styles = []
const bundle = await build({
  stdin: { resolveDir: ui, contents: `
    import {createApp} from 'vue'; import ElementPlus from 'element-plus';
    import View from './src/views/fortress/components/DesktopConsole.vue';
    window.messages=[];window.ackPixels=[];
    const offscreen = new URLSearchParams(location.search).has('offscreen');
    if (!offscreen) Object.defineProperty(HTMLCanvasElement.prototype, 'transferControlToOffscreen', { value: undefined });
    else {
      const transfer = HTMLCanvasElement.prototype.transferControlToOffscreen;
      HTMLCanvasElement.prototype.transferControlToOffscreen = function () { window.canvasTransferred = true; return transfer.call(this); };
    }
    window.transferFixture={files:[],uploads:[],uploadEnabled:true,downloadEnabled:true};
    window.WebSocket=class {
      static OPEN=1; static CLOSED=3; constructor(){this.readyState=1;window.socket=this;setTimeout(()=>this.onopen?.(),0)}
      send(data){const message=JSON.parse(data);window.messages.push(message);if(message.type==='frame-ack'&&!offscreen){const c=document.querySelector('canvas');window.ackPixels.push({id:message.frameId,pixel:[...c.getContext('2d').getImageData(5,5,1,1).data]})}} close(){this.readyState=3}
    };
    createApp(View,{connection:{protocol:'rdp'}}).use(ElementPlus).mount('#app');
  ` }, bundle: true, write: false, format: 'iife', platform: 'browser',
  define: { 'process.env.NODE_ENV': '"production"', 'import.meta.env.VITE_APP_BASE_API': '"/fixture"',
    __VUE_OPTIONS_API__: 'true', __VUE_PROD_DEVTOOLS__: 'false', __VUE_PROD_HYDRATION_MISMATCH_DETAILS__: 'false' },
  plugins: [{ name: 'local-rdp-viewer', setup(builder) {
    builder.onResolve({ filter: /^vue$/ }, () => ({ path: requireUi.resolve('vue/dist/vue.esm-bundler.js') }))
    builder.onResolve({ filter: /^vue-router$|^@\/utils\/auth$|^@\/api\/|\?worker$/ }, args => ({ path: args.path, namespace: 'fixture' }))
    builder.onLoad({ filter: /.*/, namespace: 'fixture' }, args => ({ contents:
      args.path === 'vue-router' ? `export const useRoute=()=>({name:'connectRdp',params:{id:'local-ticket'},query:{width:'16',height:'16',name:'RDP GFX Fixture'}});`
      : args.path.endsWith('?worker') ? `export default class extends Worker {constructor(){super('${args.path.includes('rdpFrameWorker') ? '/rdp-worker.js' : '/vnc-worker.js'}')}}`
      : args.path.includes('/auth') ? `export const getToken=()=> 'fixture';`
      : `export const desktopTicket=()=>Promise.resolve({data:{ticket:'fixture-ticket'}});
        export const driveList=async()=>({data:window.transferFixture.files});
        export const driveUpload=async(sessionId,file,signal,onProgress)=>{const item={name:file.name,size:file.size,modified:Date.now()};window.transferFixture.uploads.push({...item,sessionId});window.transferFixture.files.push(item);onProgress(file.size)};
        export const driveDownload=async()=>{};`
    }))
    builder.onResolve({ filter: /^@\// }, args => ({ path: path.join(ui, 'src', args.path.slice(2)) + '.js' }))
    builder.onLoad({ filter: /\.vue$/ }, async args => {
      let original=await fs.readFile(args.path,'utf8');
      original=original.replace('<script setup>',"<script setup>\nimport {ref,computed,shallowRef,nextTick,watch,onMounted,onBeforeUnmount,onDeactivated} from 'vue'");
      original=original.replaceAll("new URL('../../../utils/rdpFrameWorker.js', import.meta.url)","'/rdp-worker.js'").replaceAll("new URL('../../../utils/vncFrameWorker.js', import.meta.url)","'/worker.js'");
      const { descriptor, errors } = parse(original, { filename: args.path }); assert.deepEqual(errors, [])
      const id = 'rdp-viewer-fixture', compiled = compileScript(descriptor, { id, inlineTemplate: true, genDefaultAs: '__component' })
      for (const style of descriptor.styles) styles.push(compileStyle({ source: style.content, id: 'data-v-' + id, scoped: style.scoped }).code)
      return { contents: `${compiled.content}\n__component.__scopeId='data-v-${id}';export default __component;`, loader: 'js', resolveDir: path.dirname(args.path) }
    })
  } }]
})
const worker = await build({ entryPoints: [path.join(ui, 'src/utils/rdpFrameWorker.js')], bundle: true, write: false, format: 'iife', platform: 'browser' })
const css = await fs.readFile(requireUi.resolve('element-plus/dist/index.css'))
const server = http.createServer((req, res) => {
  if (req.url === '/viewer.js' || req.url === '/rdp-worker.js') { res.setHeader('Content-Type', 'text/javascript'); res.end((req.url === '/viewer.js' ? bundle : worker).outputFiles[0].contents) }
  else if (req.url === '/element.css') { res.setHeader('Content-Type', 'text/css'); res.end(css) }
  else if (req.url === '/favicon.ico') res.writeHead(204).end()
  else res.end(`<!doctype html><meta charset="utf-8"><link rel="stylesheet" href="/element.css"><style>body{margin:0}${styles.join('\n')}</style><div id="app"></div><script src="/viewer.js"></script>`)
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
function ints(...values) { const bytes = Buffer.alloc(values.length * 4); values.forEach((value, i) => bytes.writeUInt32BE(value >>> 0, i * 4)); return bytes }
let sequence = 0
function packet(type, payload = Buffer.alloc(0), seq = ++sequence) {
  const bytes = Buffer.alloc(32 + payload.length); bytes.writeUInt32BE(0x534d5247); bytes[4] = 1; bytes[5] = type
  bytes.writeBigUInt64BE(BigInt(seq), 8); bytes.writeBigUInt64BE(BigInt(seq * 1000), 16); bytes.writeUInt32BE(payload.length, 24); payload.copy(bytes, 32); bytes.writeUInt32BE(recordCrc(bytes), 28)
  return [...bytes]
}
function command(...values) { return packet(2, ints(...values)) }
function avcFrame(bytes, frameId) {
  const metadata = Buffer.alloc(14); metadata.writeUInt32LE(1); metadata.writeUInt16LE(16, 8); metadata.writeUInt16LE(16, 10)
  const payload = Buffer.concat([metadata, Buffer.from(bytes)])
  return [command(14, frameId, frameId * 20), packet(2, Buffer.concat([ints(5, 7, 11, 0, 0x20, 0, 0, 16, 16, 16, 16, payload.length), payload])), packet(3, ints(frameId))]
}
let browser, page
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  page = await browser.newPage({ viewport: { width: 1100, height: 800 } }); page.setDefaultTimeout(15000)
  const errors = []; page.on('pageerror', error => errors.push(error.message))
  await page.goto(`http://127.0.0.1:${server.address().port}/`); await page.waitForFunction(() => Boolean(window.socket?.onmessage))
  const deliver = records => page.evaluate(items => { for (const bytes of items) window.socket.onmessage({ data: Uint8Array.from(bytes).buffer }) }, records)
  await page.evaluate(() => window.socket.onmessage({ data: JSON.stringify({ type: 'ready', transport: 'gfx', width: 16, height: 16, sessionId: 'fixture', watermark: { enabled: false },
    clipboardUploadEnabled: true, clipboardDownloadEnabled: true, clipboardMaxChars: 16384, fileTransferEnabled: true,
    fileTransferDriveName: 'PGFiles', fileTransferUploadEnabled: true, fileTransferDownloadEnabled: true, fileTransferMaxFileBytes: 1024 }) }))
  await deliver([packet(1, ints(16, 16)), command(1, 16, 16), command(2, 7, 16, 16, 0x20), command(4, 7, 0, 0, 0, 0), command(14, 1, 0), command(6, 7, 0x0000ff00, 1, 0, 0, 16, 16), packet(3, ints(1))])
  await page.waitForFunction(() => window.messages.some(m => m.type === 'frame-ack' && m.frameId === 1))
  assert.deepEqual(await page.evaluate(() => window.ackPixels[0]), { id: 1, pixel: [255, 0, 0, 255] })
  await page.getByRole('button', { name: '剪贴板', exact: true }).click()
  await page.getByLabel('本机文本').fill('远程会话示例')
  await page.getByRole('button', { name: '粘贴到远程' }).click()
  assert.deepEqual(await page.evaluate(() => window.messages.find(m => m.type === 'clipboard')), { type: 'clipboard', text: '远程会话示例', paste: true })
  await page.evaluate(() => window.socket.onmessage({ data: JSON.stringify({ type: 'clipboard', text: 'remote text' }) }))
  assert.equal(await page.getByLabel('远程文本').inputValue(), 'remote text')
  await page.getByRole('button', { name: '文件传输', exact: true }).click()
  await page.getByText(/tsclient/).waitFor()
  await page.locator('input[type=file]').setInputFiles({ name: 'sample.txt', mimeType: 'text/plain', buffer: Buffer.from('test') })
  await page.getByRole('button', { name: '下载', exact: true }).waitFor()
  assert.equal(await page.evaluate(() => window.transferFixture.uploads[0].sessionId), 'fixture')
  await page.getByRole('button', { name: '收起交换面板' }).click()
  await page.locator('canvas:not(.desktop-cursor)').click({ position: { x: 5, y: 6 } }); await page.keyboard.press('a')
  await page.waitForFunction(() => window.messages.some(m => m.type === 'key' && m.key === 'a'))
  await verifyMouseRelease(page)
  // Generate a key frame followed by a dependent delta with the real browser encoder.
  const encoded = await page.evaluate(async () => {
    const chunks = [], config = { codec: 'avc1.42e01e', width: 16, height: 16, bitrate: 200000, framerate: 30, latencyMode: 'realtime', avc: { format: 'annexb' } }
    if (!(await VideoEncoder.isConfigSupported(config)).supported) throw new Error('Fixture needs browser H.264 encoder')
    let failure = null
    const encoder = new VideoEncoder({ output(chunk) { const bytes = new Uint8Array(chunk.byteLength); chunk.copyTo(bytes); chunks.push({ type: chunk.type, bytes: [...bytes] }) }, error(error) { failure = error } })
    encoder.configure(config)
    const canvas = document.createElement('canvas'); canvas.width = canvas.height = 16
    const context = canvas.getContext('2d')
    context.fillStyle = '#0000ff'; context.fillRect(0, 0, 16, 16)
    let frame = new VideoFrame(canvas, { timestamp: 0 }); encoder.encode(frame, { keyFrame: true }); frame.close()
    context.fillStyle = '#00ff00'; context.fillRect(0, 0, 16, 16)
    frame = new VideoFrame(canvas, { timestamp: 33333 }); encoder.encode(frame); frame.close()
    await encoder.flush(); encoder.close(); if (failure) throw failure
    return chunks
  })
  assert.equal(encoded.length, 2); assert.equal(encoded[0].type, 'key'); assert.equal(encoded[1].type, 'delta')
  await fs.writeFile(path.join(output, 'avc-fixture.json'), JSON.stringify(encoded))
  await deliver(avcFrame(encoded[0].bytes, 2))
  await page.waitForFunction(() => window.messages.some(m => m.type === 'frame-ack' && m.frameId === 2))
  let pixels = await page.evaluate(() => window.ackPixels.at(-1).pixel)
  assert.ok(pixels[2] > 220 && pixels[0] < 25 && pixels[1] < 25, `H264 key pixel ${pixels}`)
  await deliver(avcFrame(encoded[1].bytes, 3))
  await page.waitForFunction(() => window.messages.some(m => m.type === 'frame-ack' && m.frameId === 3))
  pixels = await page.evaluate(() => window.ackPixels.at(-1).pixel)
  assert.ok(pixels[1] > 220 && pixels[0] < 25 && pixels[2] < 25, `H264 delta pixel ${pixels}`)
  assert.deepEqual(await page.evaluate(() => window.messages.filter(m => m.type === 'frame-ack').map(m => m.totalFramesDecoded)), [1, 2, 3])
  await page.screenshot({ path: path.join(output, 'viewer.png') })
  await deliver([packet(3, ints(4), sequence + 2)])
  await page.getByText('RDP 增量记录顺序错误', { exact: true }).waitFor()
  const ackCount = await page.evaluate(() => window.messages.filter(m => m.type === 'frame-ack').length); assert.equal(ackCount, 3)

  // A large RAW update crosses complete 64KiB WebSocket messages and split headers.
  await page.reload(); await page.waitForFunction(() => Boolean(window.socket?.onmessage)); sequence = 0
  await page.evaluate(() => window.socket.onmessage({ data: JSON.stringify({ type: 'ready', transport: 'gfx', width: 640, height: 480 }) }))
  const pixelsRaw = Buffer.alloc(640 * 480 * 4)
  for (let at = 0; at < pixelsRaw.length; at += 4) pixelsRaw[at + 1] = 255
  const rawPayload = Buffer.concat([ints(5, 7, 0, 0, 0x20, 0, 0, 640, 480, 640, 480, pixelsRaw.length), pixelsRaw])
  const rawRecords = [packet(1, ints(640, 480)), command(2, 7, 640, 480, 0x20), command(4, 7, 0, 0, 0, 0), command(14, 41, 0), packet(2, rawPayload)]
  const rawStream = Buffer.concat(rawRecords.map(item => Buffer.from(item)))
  await deliver([[...rawStream.subarray(0, 17)]])
  const rawChunks = []
  for (let at = 17; at < rawStream.length; at += 65536) rawChunks.push([...rawStream.subarray(at, at + 65536)])
  await deliver(rawChunks)
  assert.equal(await page.evaluate(() => window.messages.filter(m => m.type === 'frame-ack').length), 0)
  const rawCommit = Buffer.from(packet(3, ints(41)))
  await deliver([[...rawCommit.subarray(0, -1)]])
  assert.equal(await page.evaluate(() => window.messages.filter(m => m.type === 'frame-ack').length), 0)
  await deliver([[...rawCommit.subarray(-1)]])
  await page.waitForFunction(() => window.messages.some(m => m.type === 'frame-ack' && m.frameId === 41))
  assert.deepEqual(await page.evaluate(() => window.ackPixels), [{ id: 41, pixel: [0, 255, 0, 255] }])

  // Reassembly retains CRC enforcement; corrupt chunks cannot receive an ACK.
  const badRecord = Buffer.from(packet(4, Buffer.from('{}'))); badRecord[badRecord.length - 1] ^= 1
  await deliver([[...badRecord.subarray(0, 7)], [...badRecord.subarray(7)]])
  await page.getByText('RDP 审计记录校验失败', { exact: true }).waitFor()
  assert.equal(await page.evaluate(() => window.messages.filter(m => m.type === 'frame-ack').length), 1)

  // Old image packets must terminate the channel instead of entering an image decoder.
  await page.reload(); await page.waitForFunction(() => Boolean(window.socket?.onmessage))
  await page.evaluate(() => window.socket.onmessage({ data: JSON.stringify({ type: 'ready', transport: 'gfx', width: 16, height: 16 }) }))
  const legacy = Buffer.alloc(33); legacy.writeUInt32BE(0x534d5244); legacy[4] = 1; legacy[5] = 2
  legacy.writeUInt16BE(3, 6); legacy.writeUInt32BE(1, 8); legacy.writeInt32BE(16, 20); legacy.writeInt32BE(16, 24); legacy.writeInt32BE(1, 28); legacy[32] = 0xff
  await deliver([[...legacy]])
  await page.getByText('RDP 审计记录格式错误', { exact: true }).waitFor()
  assert.equal(await page.evaluate(() => window.socket.readyState), 3)
  assert.equal(await page.evaluate(() => window.messages.filter(m => m.type === 'frame-ack').length), 0)

  await page.reload(); await page.waitForFunction(() => Boolean(window.socket?.onmessage))
  await page.evaluate(() => window.socket.onmessage({ data: JSON.stringify({ type: 'ready', transport: 'jpeg', width: 16, height: 16 }) }))
  await page.getByText('桌面服务与浏览器协议版本不一致', { exact: true }).waitFor()
  assert.equal(await page.evaluate(() => window.socket.readyState), 3)

  // The primary path transfers the canvas; its frame must actually be visible, not just acknowledged.
  await page.goto(`http://127.0.0.1:${server.address().port}/?offscreen`)
  await page.waitForFunction(() => Boolean(window.socket?.onmessage))
  await page.evaluate(() => window.socket.onmessage({ data: JSON.stringify({ type: 'ready', transport: 'gfx' }) }))
  sequence = 0
  await deliver([packet(1, ints(64, 64)), command(1, 64, 64), command(2, 7, 64, 64, 0x20),
    command(4, 7, 0, 0, 0, 0), command(14, 52, 0), command(6, 7, 0xff000000, 1, 0, 0, 64, 64), packet(3, ints(52))])
  await page.waitForFunction(() => window.canvasTransferred && window.messages.some(m => m.type === 'frame-ack' && m.frameId === 52))
  const screenshot = await page.locator('canvas:not(.desktop-cursor)').screenshot()
  const pixel = await page.evaluate(async base64 => {
    const image = new Image(); image.src = 'data:image/png;base64,' + base64; await image.decode()
    const test = document.createElement('canvas'); test.width = image.width; test.height = image.height
    const context = test.getContext('2d'); context.drawImage(image, 0, 0)
    return [...context.getImageData(5, 5, 1, 1).data]
  }, screenshot.toString('base64'))
  assert.deepEqual(pixel, [0, 0, 255, 255])
  assert.deepEqual(errors, []); await page.close()
  console.log(JSON.stringify({protocol:'rdp',workerCanvas:true,offscreenAndFallback:true,mouseReleaseAndBlur:true,realAvcKeyAndDelta:true,ackAfterDrawing:true,rejectsSequenceGap:true,rejectsLegacy:true,largeRawChunks:true,splitHeaderAndCommit:true,chunkCrcEnforced:true,screenshot:path.join(output,'viewer.png')}))
} catch (error) {
  if (page) console.error(await page.evaluate(() => ({ text: document.body.innerText, messages: window.messages, ackPixels: window.ackPixels })))
  throw error
} finally { await browser?.close(); await new Promise(resolve => server.close(resolve)) }
