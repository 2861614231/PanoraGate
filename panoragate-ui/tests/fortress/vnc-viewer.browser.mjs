import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import http from 'node:http'
import path from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { recordCrc } from '../../src/utils/vncFrameDecoder.js'
import { verifyMouseRelease } from './desktop-pointer-fixture.mjs'

// Actual Vue connection view and actual Worker; local transport fixtures only.
const root = fileURLToPath(new URL('../../../', import.meta.url))
const ui = path.join(root, 'panoragate-ui')
const requireUi = createRequire(path.join(ui, 'package.json'))
const requireRuntime = createRequire(process.env.VT_NODE_MODULES ? path.join(process.env.VT_NODE_MODULES, 'package.json') : import.meta.url)
const { chromium } = requireRuntime('playwright')
const { build } = createRequire(requireUi.resolve('vite/package.json'))('esbuild')
const { parse, compileScript, compileStyle } = requireUi('vue/compiler-sfc')
const output = path.join(root, process.env.VT_BROWSER_CHANNEL === 'msedge' ? 'target/vnc-viewer-verification-edge' : 'target/vnc-viewer-verification')
await fs.mkdir(output, { recursive: true })
const styles = []
const bundle = await build({
  stdin: { resolveDir: ui, contents: `
    import {createApp} from 'vue'; import ElementPlus from 'element-plus';
    import View from './src/views/fortress/components/DesktopConsole.vue';
    window.messages=[];window.workerFrames=[];window.ackPixels=[];window.workerDraws=[];
    const mode = new URLSearchParams(location.search).get('renderer') || 'offscreen';
    if (mode === 'bitmap') Object.defineProperty(HTMLCanvasElement.prototype, 'transferControlToOffscreen', { value: undefined });
    const NativeWorker = window.Worker;
    window.Worker = class extends NativeWorker {
      constructor(...args) {
        super(...args);
        this.addEventListener('message', ({data}) => {
          if (data.type === 'renderer-ready') window.rendererMode = data.mode;
          if (data.type === 'renderer-fallback') window.didFallback = true;
          if (data.type === 'fixture-draw') window.workerDraws.push(data.rect);
          if (data.type === 'frame') window.workerFrames.push({ack:data.ack, rendered:data.rendered,
            patch:data.bitmap ? [data.x,data.y,data.bitmap.width,data.bitmap.height] : null,
            cursor:data.cursorState ? [data.cursorState.x,data.cursorState.y,'shape' in data.cursorState] : null});
        });
        if (mode === 'recover') this.postMessage({type:'fixture-reject-offscreen'});
      }
    };
    window.WebSocket=class {
      static OPEN=1; static CLOSED=3; constructor(){this.readyState=1;window.socket=this;setTimeout(()=>this.onopen?.(),0)}
      send(data){
        const message=JSON.parse(data); window.messages.push(message);
        if(message.type==='vnc-ack' && window.rendererMode==='bitmap') {
          const c=document.querySelector('canvas:not(.desktop-cursor)'), ctx=c.getContext('2d');
          window.ackPixels.push([message.sequence,[...ctx.getImageData(5,5,1,1).data],[...ctx.getImageData(10,5,1,1).data]]);
        }
      } close(){this.readyState=2}
      complete(code=1000,wasClean=true){this.readyState=3;this.onclose?.({code,wasClean})}
    };
    createApp(View,{connection:{protocol:'vnc',endpointId:'vnc-target',ipId:'vnc-ip',accountId:'vnc-root'}}).use(ElementPlus).mount('#app');
  ` },
  bundle: true, write: false, format: 'iife', platform: 'browser',
  define: { 'process.env.NODE_ENV': '"production"', 'import.meta.env.VITE_APP_BASE_API': '"/fixture"',
    __VUE_OPTIONS_API__: 'true', __VUE_PROD_DEVTOOLS__: 'false', __VUE_PROD_HYDRATION_MISMATCH_DETAILS__: 'false' },
  plugins: [{ name: 'local-vnc-viewer', setup(builder) {
    builder.onResolve({ filter: /^vue$/ }, () => ({ path: requireUi.resolve('vue/dist/vue.esm-bundler.js') }))
    builder.onResolve({ filter: /^vue-router$|^@\/utils\/auth$|^@\/api\/|\?worker$/ }, args => ({ path: args.path, namespace: 'fixture' }))
    builder.onLoad({ filter: /.*/, namespace: 'fixture' }, args => ({ contents:
      args.path === 'vue-router' ? `export const useRoute=()=>({name:'connectVnc',params:{id:'local-ticket'},query:{width:'16',height:'16',name:'VNC Fixture'}});`
      : args.path.endsWith('?worker') ? `export default class extends Worker {constructor(){super('/worker.js')}}`
      : args.path.includes('/auth') ? `export const getToken=()=> 'fixture';`
      : `export const desktopTicket=data=>{window.ticketRequest=data;return Promise.resolve({data:{ticket:'fixture-ticket'}})};export const driveList=async()=>({data:[]}), driveUpload=async()=>{}, driveDownload=async()=>{};`
    }))
    builder.onResolve({ filter: /^@\// }, args => ({ path: path.join(ui, 'src', args.path.slice(2)) + '.js' }))
    builder.onLoad({ filter: /\.vue$/ }, async args => {
      let original=await fs.readFile(args.path,'utf8');
      original=original.replace('<script setup>',"<script setup>\nimport {ref,computed,shallowRef,nextTick,watch,onMounted,onBeforeUnmount,onDeactivated} from 'vue'");
      original=original.replaceAll("new URL('../../../utils/rdpFrameWorker.js', import.meta.url)","'/rdp-worker.js'").replaceAll("new URL('../../../utils/vncFrameWorker.js', import.meta.url)","'/worker.js'");
      const { descriptor, errors } = parse(original, { filename: args.path }); assert.deepEqual(errors, [])
      const id = 'vnc-viewer-fixture', compiled = compileScript(descriptor, { id, inlineTemplate: true, genDefaultAs: '__component' })
      for (const style of descriptor.styles) styles.push(compileStyle({ source: style.content, id: 'data-v-' + id, scoped: style.scoped }).code)
      return { contents: `${compiled.content}\n__component.__scopeId='data-v-${id}';export default __component;`, loader: 'js', resolveDir: path.dirname(args.path) }
    })
  } }]
})
const worker = await build({ entryPoints: [path.join(ui, 'src/utils/vncFrameWorker.js')], bundle: true, write: false, format: 'iife', platform: 'browser' })
const workerSource = worker.outputFiles[0].text + `
  const context = self.OffscreenCanvasRenderingContext2D?.prototype;
  if (context) {
    const putImageData = context.putImageData;
    context.putImageData = function(...args) {
      putImageData.apply(this, args);
      self.postMessage({type:'fixture-draw', rect:args.slice(3)});
    };
  }
  self.addEventListener('message', ({data}) => {
    if (data?.type !== 'fixture-reject-offscreen') return;
    const getContext = OffscreenCanvas.prototype.getContext;
    OffscreenCanvas.prototype.getContext = function(...args) {
      // The 1×1 capability probe succeeds, but the transferred surface cannot be initialized.
      return this.width === 1 ? getContext.call(this, ...args) : null;
    };
  });`
const css = await fs.readFile(requireUi.resolve('element-plus/dist/index.css'))
const server = http.createServer((req, res) => {
  if (req.url === '/viewer.js' || req.url === '/worker.js') { res.setHeader('Content-Type', 'text/javascript'); res.end(req.url === '/viewer.js' ? bundle.outputFiles[0].contents : workerSource) }
  else if (req.url === '/element.css') { res.setHeader('Content-Type', 'text/css'); res.end(css) }
  else if (req.url === '/favicon.ico') res.writeHead(204).end()
  else res.end(`<!doctype html><meta charset="utf-8"><link rel="stylesheet" href="/element.css"><style>body{margin:0}#app{height:100dvh}${styles.join('\n')}</style><div id="app"></div><script src="/viewer.js"></script>`)
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
function packet(type, seq, payload = Buffer.alloc(0)) {
  const bytes = Buffer.alloc(32 + payload.length); bytes.writeUInt32BE(0x534d5641); bytes[4] = 1; bytes[5] = type
  bytes.writeBigUInt64BE(BigInt(seq), 8); bytes.writeBigUInt64BE(BigInt(seq * 1000), 16); bytes.writeUInt32BE(payload.length, 24); payload.copy(bytes, 32); bytes.writeUInt32BE(recordCrc(bytes), 28)
  return [...bytes]
}
function rect(x, y, w, h, encoding, payload = Buffer.alloc(0)) {
  const bytes = Buffer.alloc(12); bytes.writeUInt16BE(x); bytes.writeUInt16BE(y, 2); bytes.writeUInt16BE(w, 4); bytes.writeUInt16BE(h, 6); bytes.writeInt32BE(encoding, 8); return Buffer.concat([bytes, payload])
}
let browser
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  const page = await browser.newPage({ viewport: { width: 1100, height: 800 } }); page.setDefaultTimeout(10000)
  const errors = []; page.on('pageerror', error => errors.push(error.message))
  const canvas = page.locator('canvas:not(.desktop-cursor)'), cursor = page.locator('.desktop-cursor')
  const deliver = (...records) => page.evaluate(items => {
    for (const bytes of items) window.socket.onmessage({ data: Uint8Array.from(bytes).buffer })
  }, records)
  const waitAck = sequence => page.waitForFunction(s => window.messages.some(m => m.type === 'vnc-ack' && m.sequence === s), String(sequence))
  const acks = () => page.evaluate(() => window.messages.filter(m => m.type === 'vnc-ack').map(m => m.sequence))
  const red = [255, 0, 0, 255], green = [0, 255, 0, 255], blue = [0, 0, 255, 255], black = [0, 0, 0, 255]
  const init = Buffer.alloc(8); init.writeUInt32BE(64); init.writeUInt32BE(64, 4)
  const pixels = Buffer.alloc(64 * 64 * 4); for (let i = 0; i < pixels.length; i += 4) pixels[i + 2] = 255
  const rawGreen = Buffer.from([0, 255, 0, 0]), rawBlue = Buffer.from([255, 0, 0, 0])
  for (const mode of ['bitmap', 'offscreen', 'recover']) {
    await page.goto(`http://127.0.0.1:${server.address().port}/?renderer=${mode}`)
    await page.waitForFunction(() => Boolean(window.socket?.onmessage))
    const readPixels = async (...points) => {
      if (mode !== 'offscreen') return canvas.evaluate((c, coords) => coords.map(([x, y]) => [...c.getContext('2d').getImageData(x, y, 1, 1).data]), points)
      const screenshot = await canvas.screenshot({ style: '.watermark { visibility: hidden; }' })
      return page.evaluate(async ({ base64, coords }) => {
        const image = new Image(); image.src = 'data:image/png;base64,' + base64; await image.decode()
        const sample = document.createElement('canvas'); sample.width = image.width; sample.height = image.height
        const ctx = sample.getContext('2d'); ctx.drawImage(image, 0, 0)
        return coords.map(([x, y]) => [...ctx.getImageData(x, y, 1, 1).data])
      }, { base64: screenshot.toString('base64'), coords: points })
    }
    await page.evaluate(() => {
      window.socket.onmessage({ data: JSON.stringify({ type: 'session', sessionId: 'fixture', accountName: 'root', manualLogin: false }) })
      window.socket.onmessage({ data: JSON.stringify({ type: 'ready', transport: 'rfb' }) })
    })
    await deliver(packet(1, 1, init), packet(2, 2, rect(0, 0, 64, 64, 0, pixels)), packet(3, 3))
    await waitAck(3)
    await page.getByText('授权账号：root', { exact: true }).waitFor()
    assert.deepEqual(await page.evaluate(() => window.ticketRequest),
      { protocol: 'vnc', endpointId: 'vnc-target', ipId: 'vnc-ip', accountId: 'vnc-root', width: 1280, height: 720 })
    assert.equal(await page.evaluate(() => window.rendererMode), mode === 'offscreen' ? 'offscreen' : 'bitmap')
    if (mode === 'recover') assert.equal(await page.evaluate(() => window.didFallback), true)
    assert.deepEqual(await readPixels([5, 5]), [red])
    if (mode === 'bitmap') {
      await canvas.click({ position: { x: 5, y: 6 } }); await page.keyboard.press('a')
      await page.waitForFunction(() => window.messages.some(m => m.type === 'key' && m.key === 'a'))
      assert.ok((await page.evaluate(() => window.messages)).some(m => m.type === 'mouse' && m.action === 'down'))
      await verifyMouseRelease(page)
    }

    // A one-pixel delta must not overwrite undamaged pixels or be acknowledged without FRAME.
    await deliver(packet(2, 4, rect(5, 5, 1, 1, 0, rawGreen)))
    assert.deepEqual(await readPixels([5, 5]), [red]); assert.deepEqual(await acks(), ['3'])
    await deliver(packet(3, 5)); await waitAck(5)
    assert.deepEqual(await readPixels([5, 5], [10, 5]), [green, red])
    if (mode !== 'offscreen') {
      assert.deepEqual(await page.evaluate(() => window.workerFrames.find(f => f.ack === '5').patch), [5, 5, 1, 1])
      assert.deepEqual(await page.evaluate(() => window.ackPixels.at(-1)), ['5', green, red])
    }

    await deliver(packet(2, 6, rect(1, 0, 2, 1, -239, Buffer.concat([rawBlue, rawGreen, Buffer.from([0x80])]))),
      packet(2, 7, rect(10, 10, 0, 0, -232)), packet(3, 8))
    await waitAck(8)
    assert.deepEqual(await cursor.evaluate(c => [c.hidden, c.style.left, ...c.getContext('2d').getImageData(0, 0, 2, 1).data]),
      [false, '14.0625%', ...blue, 0, 0, 0, 0])
    await deliver(packet(4, 9, Buffer.from([5, 0, 0, 16, 0, 10])))
    await page.waitForFunction(() => window.workerFrames.at(-1)?.cursor?.[0] === 16)
    assert.deepEqual(await page.evaluate(() => window.workerFrames.at(-1)),
      { ack: null, rendered: mode === 'offscreen', patch: null, cursor: [16, 10, false] })
    // The live overlay moves; the desktop pixels are not repainted for the input echo.
    assert.equal(await cursor.evaluate(c => c.style.left), '23.4375%')
    if (mode !== 'offscreen') assert.deepEqual(await readPixels([9, 10], [15, 10]), [red, red])
    assert.deepEqual(await acks(), ['3', '5', '8'])
    await deliver(packet(2, 10, rect(0, 0, 0, 0, -239)), packet(3, 11))
    await waitAck(11); assert.equal(await cursor.evaluate(c => c.hidden), true)
    await deliver(packet(2, 12, rect(0, 0, 32, 24, -223)), packet(2, 13, rect(10, 5, 1, 1, 0, rawBlue)), packet(3, 14))
    await waitAck(14)
    assert.deepEqual(await readPixels([5, 5], [10, 5]), [black, blue])
    assert.deepEqual(await canvas.evaluate(c => [c.getBoundingClientRect().width, c.getBoundingClientRect().height]), [32, 24])
    if (mode === 'offscreen') {
      assert.deepEqual(await page.evaluate(() => window.workerDraws), [[0, 0, 64, 64], [5, 5, 1, 1], [0, 0, 32, 24]])
      await page.screenshot({ path: path.join(output, 'viewer.png') })
    }
    await deliver(packet(3, 16))
    await page.getByText('VNC 增量记录顺序错误', { exact: true }).waitFor()
    assert.deepEqual(await acks(), ['3', '5', '8', '11', '14'])
  }

  // A height-constrained framebuffer must not leave a clickable dark strip beside it.
  const dimensions = Buffer.alloc(8); dimensions.writeUInt32BE(1920); dimensions.writeUInt32BE(1200, 4)
  const solid = Buffer.concat([Buffer.alloc(4), rawBlue]) // RRE fill, no subrectangles.
  for (const mode of ['offscreen', 'bitmap']) {
    await page.setViewportSize({ width: 1900, height: 850 })
    await page.goto(`http://127.0.0.1:${server.address().port}/?renderer=${mode}`)
    await page.waitForFunction(() => Boolean(window.socket?.onmessage))
    await page.evaluate(() => window.socket.onmessage({ data: JSON.stringify({ type: 'ready', transport: 'rfb' }) }))
    await deliver(packet(1, 1, dimensions), packet(2, 2, rect(0, 0, 1920, 1200, 2, solid)), packet(3, 3))
    await waitAck(3)
    const surface = page.locator('.desktop-surface')
    const checkFit = async () => {
      const box = await canvas.boundingBox(), hit = await surface.boundingBox()
      for (const edge of ['x', 'y', 'width', 'height']) assert.ok(Math.abs(box[edge] - hit[edge]) < 1, `canvas ${edge} ${box[edge]} != hit surface ${hit[edge]}`)
      assert.ok(Math.abs(box.width - box.height * 1.6) < 1, 'framebuffer aspect ratio stays intact')
      return box
    }
    const wide = await checkFit()
    assert.ok(wide.x > 50 && Math.abs(wide.x * 2 + wide.width - 1900) < 2, 'height-limited image is centered')
    await page.mouse.click(1880, wide.y + wide.height / 2)
    assert.equal(await page.evaluate(() => window.messages.filter(m => m.type === 'mouse' && m.action === 'down').length), 0)
    if (mode === 'offscreen') await page.screenshot({ path: path.join(output, 'viewer-wide.png') })
    await page.setViewportSize({ width: 780, height: 900 })
    await page.waitForFunction(() => document.querySelector('canvas:not(.desktop-cursor)').getBoundingClientRect().width <= 780)
    const narrow = await checkFit()
    await page.mouse.click(narrow.x + narrow.width * 0.92, narrow.y + narrow.height * 0.84)
    const down = await page.evaluate(() => window.messages.find(m => m.type === 'mouse' && m.action === 'down'))
    assert.ok(down && Math.abs(down.x - 1920 * 0.92) < 4 && Math.abs(down.y - 1200 * 0.84) < 4, JSON.stringify(down))
    assert.deepEqual(await acks(), ['3']) // Resizing the page does not request a new desktop frame.
    await page.getByRole('button', { name: '断开连接' }).click()
    await page.getByRole('status').filter({ hasText: '正在断开连接' }).waitFor()
    assert.equal(await canvas.count(), 0)
    assert.deepEqual(await page.evaluate(() => window.messages.filter(m => m.type === 'close')), [{ type: 'close' }])
    assert.equal(await page.evaluate(() => window.socket.readyState), 2)
    await page.evaluate(normal => window.socket.complete(normal ? 1000 : 1006, normal), mode === 'offscreen')
    await page.getByRole('status').filter({ hasText: mode === 'offscreen' ? '连接已关闭' : '未收到正常关闭确认' }).waitFor()
  }
  assert.deepEqual(errors, []); await page.close()
  console.log(JSON.stringify({ offscreen: true, bitmapFallback: true, recoveryAfterTransfer: true, dirtyPatch: true,
    cursorOnly: true, input: true, mouseReleaseAndBlur: true, resize: true, matchingCanvasAndHitArea: true,
    ackAfterDraw: true, rejectsSequenceGap: true, clearsOldFrameOnClose: true, distinguishesAbnormalClose: true,
    errors, screenshot: path.join(output, 'viewer-wide.png') }))
} finally {
  await browser?.close(); await new Promise(resolve => server.close(resolve))
}
