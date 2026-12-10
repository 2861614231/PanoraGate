import { ref, onMounted, onUpdated, onActivated, onDeactivated, onBeforeUnmount } from 'vue'

export function useListHeight(content) {
  const height = ref()
  let observer, frame
  const pixels = value => Number.parseFloat(value) || 0

  function measure() {
    const element = content.value?.$el || content.value, viewport = element?.closest('.app-main')
    if (!viewport || !element.getClientRects().length) return
    // Reserve the actual pagination, panel padding and any content below the table.
    // Use content coordinates so scrolling the page cannot change the table height.
    let reserved = 0, current = element
    while (current && current !== viewport) {
      reserved += pixels(getComputedStyle(current).marginBottom)
      for (let sibling = current.nextElementSibling; sibling; sibling = sibling.nextElementSibling) {
        const style = getComputedStyle(sibling)
        if (!sibling.getClientRects().length || ['absolute', 'fixed'].includes(style.position)) continue
        reserved += sibling.getBoundingClientRect().height + pixels(style.marginTop) + pixels(style.marginBottom)
      }
      current = current.parentElement
      if (current) {
        const style = getComputedStyle(current)
        reserved += pixels(style.paddingBottom) + pixels(style.borderBottomWidth)
      }
    }
    const top = element.getBoundingClientRect().top - viewport.getBoundingClientRect().top + viewport.scrollTop
    const availableHeight = Math.min(viewport.clientHeight, window.innerHeight - viewport.getBoundingClientRect().top)
    // Short windows can scroll the page while retaining a usable table viewport.
    height.value = Math.max(200, Math.floor(availableHeight - top - reserved))
  }
  function schedule() {
    cancelAnimationFrame(frame)
    frame = requestAnimationFrame(measure)
  }
  function stop() {
    cancelAnimationFrame(frame)
    observer?.disconnect()
    window.removeEventListener('resize', schedule)
  }
  function start() {
    stop()
    observer = new ResizeObserver(schedule)
    let element = (content.value?.$el || content.value)?.parentElement
    while (element) {
      observer.observe(element)
      if (element.matches('.app-main')) break
      element = element.parentElement
    }
    window.addEventListener('resize', schedule)
    schedule()
  }
  onMounted(start)
  onActivated(start)
  onUpdated(schedule)
  onDeactivated(stop)
  onBeforeUnmount(stop)
  return height
}
