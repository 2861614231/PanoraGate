const launchHashPattern = /^#connect-[a-f0-9]{32}$/

export function openConnectionWindow(resolveHref, launch) {
  let tab, channel, timeout
  try {
    const nonce = Array.from(crypto.getRandomValues(new Uint8Array(16)), byte => byte.toString(16).padStart(2, '0')).join('')
    const hash = `#connect-${nonce}`
    const href = resolveHref(hash)
    channel = new BroadcastChannel(hash)
    tab = window.open('', '_blank')
    if (!tab) { channel.close(); return false }
    tab.opener = null
    timeout = setTimeout(() => channel.close(), 30000)
    channel.onmessage = ({ data }) => {
      if (data !== 'ready') return
      channel.postMessage(launch)
      clearTimeout(timeout)
      channel.close()
    }
    tab.location.replace(href)
    return true
  } catch {
    clearTimeout(timeout)
    channel?.close()
    tab?.close()
    return false
  }
}

export function receiveConnection(hash, timeoutMs = 3000) {
  if (!launchHashPattern.test(hash) || typeof BroadcastChannel === 'undefined') return Promise.resolve(null)
  return new Promise(resolve => {
    const channel = new BroadcastChannel(hash)
    const timeout = setTimeout(() => finish(null), timeoutMs)
    function finish(launch) {
      clearTimeout(timeout)
      channel.close()
      resolve(launch)
    }
    channel.onmessage = ({ data }) => { if (data?.payload) finish(data) }
    channel.postMessage('ready')
  })
}
