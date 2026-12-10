/** Negotiate the destination canvas before processing binary desktop records. */
export function createDesktopWorkerRenderer(notify) {
  let canvas = null, context = null, ready = Promise.resolve(), finishSetup = null
  return {
    get canvas() { return canvas },
    get context() { return context },
    get ready() { return ready },
    handle(message) {
      if (message?.type === 'renderer-probe') {
        if (!finishSetup && !canvas) {
          ready = new Promise(resolve => { finishSetup = resolve })
          let supported = false
          try { supported = typeof OffscreenCanvas !== 'undefined' && Boolean(new OffscreenCanvas(1, 1).getContext('2d')) } catch {}
          notify({ type: 'renderer-capabilities', offscreen2d: supported })
        }
        return true
      }
      if (message?.type !== 'renderer-init') return false
      if (!finishSetup) return true
      try {
        if (message.canvas) {
          const target = message.canvas.getContext('2d', { alpha: false })
          if (!target) throw new Error('Worker 画布初始化失败')
          canvas = message.canvas; context = target
        }
      } catch {
        notify({ type: 'renderer-fallback' })
        return true
      }
      notify({ type: 'renderer-ready', mode: canvas ? 'offscreen' : 'bitmap' })
      finishSetup(); finishSetup = null
      return true
    }
  }
}
