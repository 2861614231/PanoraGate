import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import http from 'node:http'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
const ui = fileURLToPath(new URL('../../', import.meta.url)), requireUi = createRequire(path.join(ui, 'package.json'))
const requireRuntime = createRequire(process.env.VT_NODE_MODULES ? path.join(process.env.VT_NODE_MODULES, 'package.json') : import.meta.url)
const { chromium } = requireRuntime('playwright'), { build } = createRequire(requireUi.resolve('vite/package.json'))('esbuild')
const { parse, compileScript } = requireUi('vue/compiler-sfc')
const code = await build({ stdin: { resolveDir: ui, contents: `
import {createApp} from 'vue';import ElementPlus from 'element-plus';import Replay from './src/views/fortress/components/DesktopReplay.vue';
const query=new URLSearchParams(location.search);window.revokeCount=0;const revoke=URL.revokeObjectURL;URL.revokeObjectURL=value=>{window.revokeCount++;revoke(value)};
window.app=createApp(Replay,{session:{id:'fixture',protocol:query.get('protocol')||'rdp',recordingState:query.has('recovered')?'RECOVERED':'READY'}});window.app.use(ElementPlus).mount('#app');
` }, bundle: true, write: false, format: 'iife', platform: 'browser', define: { 'process.env.NODE_ENV': '"production"', __VUE_OPTIONS_API__: 'true', __VUE_PROD_DEVTOOLS__: 'false', __VUE_PROD_HYDRATION_MISMATCH_DETAILS__: 'false' },
plugins: [{ name: 'replay-fixture', setup(builder) {
  builder.onResolve({ filter: /^vue$/ }, () => ({ path: requireUi.resolve('vue/dist/vue.esm-bundler.js') }))
  builder.onResolve({ filter: /^@\/api\/fortress\/desktop$/ }, () => ({ path: 'desktop', namespace: 'fixture' }))
  builder.onLoad({ filter: /.*/, namespace: 'fixture' }, () => ({ contents: `
export async function desktopRecording(){
 const query=new URLSearchParams(location.search);if(!query.has('legacy'))return (await fetch('/sample-'+(query.get('protocol')||'rdp')+'.mp4')).blob();
 const canvas=document.createElement('canvas');canvas.width=canvas.height=16;const context=canvas.getContext('2d');context.fillStyle='#ff0000';context.fillRect(0,0,16,16);
 const jpeg=await new Promise(resolve=>canvas.toBlob(resolve,'image/jpeg'));
 const header=new ArrayBuffer(24),h=new DataView(header);h.setUint32(0,0x534d5252);h.setUint32(4,1);h.setInt32(8,16);h.setInt32(12,16);
 const descriptor=new ArrayBuffer(16),d=new DataView(descriptor);d.setInt32(8,1);d.setInt32(12,32+jpeg.size);
 const packet=new ArrayBuffer(32),p=new DataView(packet);p.setUint32(0,0x534d5244);p.setUint8(4,1);p.setUint8(5,2);p.setUint16(6,3);p.setInt32(20,16);p.setInt32(24,16);p.setInt32(28,jpeg.size);
 return new Blob([header,descriptor,packet,jpeg]);
}` }))
  builder.onResolve({ filter: /^@\// }, args => ({ path: path.join(ui, 'src', args.path.slice(2)) }))
  builder.onLoad({ filter: /\.vue$/ }, async args => {
    const original = (await fs.readFile(args.path, 'utf8')).replace('<script setup>', "<script setup>\nimport {ref,onMounted,onBeforeUnmount,nextTick} from 'vue'")
    const { descriptor, errors } = parse(original, { filename: args.path }); assert.deepEqual(errors, [])
    const compiled = compileScript(descriptor, { id: 'replay', inlineTemplate: true, genDefaultAs: '__component' })
    return { contents: compiled.content + '\nexport default __component', loader: 'js', resolveDir: path.dirname(args.path) }
  })
} }] })
const native = path.join(ui, '..', 'panoragate-fortress', 'panoragate-native-audit', 'target', 'browser-fixtures')
const samples = { rdp: await fs.readFile(path.join(native, 'rdp.mp4')), vnc: await fs.readFile(path.join(native, 'vnc.mp4')) }
const server = http.createServer((req, res) => {
  if (req.url === '/replay.js') { res.setHeader('Content-Type', 'text/javascript'); res.end(code.outputFiles[0].contents) }
  else if (/^\/sample-(rdp|vnc)\.mp4$/.test(req.url)) { res.setHeader('Content-Type', 'video/mp4'); res.end(samples[req.url.includes('rdp') ? 'rdp' : 'vnc']) }
  else res.end('<!doctype html><meta charset="utf-8"><div id="app"></div><script src="/replay.js"></script>')
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
let browser
try {
  browser = await chromium.launch({ channel: process.env.VT_BROWSER_CHANNEL || 'chrome', headless: true })
  const page = await browser.newPage(), errors = []; page.on('pageerror', error => errors.push(error.message))
  for (const protocol of ['rdp', 'vnc']) {
    await page.goto(`http://127.0.0.1:${server.address().port}/?protocol=${protocol}&recovered`)
    await page.waitForFunction(() => document.querySelector('video')?.readyState >= 2)
    const decoded = await page.locator('video').evaluate(async video => {
      // The native fixture is only 120ms long; keep it playing until a presented frame is observed.
      video.loop = true; video.muted = true
      // Skip the genuine sub-millisecond surface initialization frames in this short fixture.
      await new Promise(resolve => { video.addEventListener('seeked', resolve, { once: true }); video.currentTime = video.duration / 2 })
      const canvas = document.createElement('canvas'); canvas.width = canvas.height = 16
      const context = canvas.getContext('2d')
      const presented = new Promise((resolve, reject) => {
        const samples = []
        const timeout = setTimeout(() => reject(new Error('No decoded replay frame '+JSON.stringify({duration:video.duration,time:video.currentTime,width:video.videoWidth,samples}))), 5000)
        const inspect = (_, metadata) => {
          context.drawImage(video, 0, 0)
          const pixel = [...context.getImageData(5, 5, 1, 1).data]
          if(samples.length<8)samples.push({pixel,time:metadata.mediaTime})
          if (pixel[0] > 230 && pixel[1] < 25 && pixel[2] < 25) { clearTimeout(timeout); resolve(pixel) }
          else video.requestVideoFrameCallback(inspect)
        }
        video.requestVideoFrameCallback(inspect)
      })
      await video.play(); const pixel = await presented; video.pause()
      return { width: video.videoWidth, duration: video.duration, pixel }
    })
    assert.equal(decoded.width, 16); assert.ok(decoded.duration > 0)
    assert.ok(decoded.pixel[0] > 230 && decoded.pixel[1] < 25 && decoded.pixel[2] < 25, `${protocol} decoded pixel ${decoded.pixel}`)
    assert.ok((await page.locator('body').innerText()).includes('未知尾部未包含'))
    await page.evaluate(() => window.app.unmount()); assert.equal(await page.evaluate(() => window.revokeCount), 1)
  }
  await page.goto(`http://127.0.0.1:${server.address().port}/?legacy`)
  await page.getByRole('button', { name: '从头播放', exact: true }).click()
  await page.waitForFunction(() => { const c=document.querySelector('canvas');return c?.width===16&&c.getContext('2d').getImageData(5,5,1,1).data[0]>230 })
  assert.equal(await page.locator('video').count(), 0); assert.deepEqual(errors, [])
  console.log(JSON.stringify({ rdpMp4: true, vncMp4: true, legacySmrr: true, recoveredNotice: true, objectUrlCleanup: true }))
} finally { await browser?.close(); await new Promise(resolve => server.close(resolve)) }
