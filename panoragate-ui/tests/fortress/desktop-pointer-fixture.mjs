import assert from 'node:assert/strict'

// Exercise the actual shared connection view, including browser event routing outside Canvas.
export async function verifyMouseRelease(page) {
  const canvas = page.locator('canvas:not(.desktop-cursor)')
  const bounds = await canvas.boundingBox()
  const x = bounds.x + bounds.width / 2, y = bounds.y + bounds.height / 2
  const mark = () => page.evaluate(() => window.messages.length)
  const mouseMessages = start => page.evaluate(index => window.messages.slice(index).filter(message => message.type === 'mouse'), start)

  await page.mouse.move(x, y)
  let start = await mark()
  await page.mouse.down()
  await page.mouse.move(5, 5)
  await page.mouse.up()
  let messages = await mouseMessages(start)
  assert.deepEqual(messages.filter(message => message.action === 'up').map(message => [message.button, message.buttons]), [[0, 0]])

  // Releasing left outside must preserve right; the Canvas release must not be duplicated.
  await page.mouse.move(x, y)
  start = await mark()
  await page.mouse.down({ button: 'left' })
  await page.mouse.down({ button: 'right' })
  await page.mouse.move(5, 5)
  await page.mouse.up({ button: 'left' })
  await page.mouse.move(x, y)
  await page.mouse.up({ button: 'right' })
  messages = await mouseMessages(start)
  assert.deepEqual(messages.filter(message => message.action === 'down').map(message => [message.button, message.buttons]), [[0, 1], [2, 3]])
  assert.deepEqual(messages.filter(message => message.action === 'up').map(message => [message.button, message.buttons]), [[0, 2], [2, 0]])

  // A release outside the browser can be inferred from the next movement's DOM button state.
  start = await mark()
  await page.mouse.down()
  await canvas.evaluate(element => {
    const rect = element.getBoundingClientRect()
    element.dispatchEvent(new MouseEvent('mousemove', { bubbles: true, buttons: 0, clientX: rect.x + 1, clientY: rect.y + 1 }))
  })
  await page.mouse.up()
  messages = await mouseMessages(start)
  assert.equal(messages.filter(message => message.action === 'up' && message.button === 0).length, 1)

  // Window focus loss releases each held button once, preserving DOM middle/right bit order.
  start = await mark()
  await page.mouse.down({ button: 'left' })
  await page.mouse.down({ button: 'middle' })
  await page.mouse.down({ button: 'right' })
  await page.evaluate(() => window.dispatchEvent(new Event('blur')))
  await page.mouse.up({ button: 'left' })
  await page.mouse.up({ button: 'middle' })
  await page.mouse.up({ button: 'right' })
  messages = await mouseMessages(start)
  assert.deepEqual(messages.filter(message => message.action === 'down').map(message => [message.button, message.buttons]), [[0, 1], [1, 5], [2, 7]])
  assert.deepEqual(messages.filter(message => message.action === 'up').map(message => [message.button, message.buttons]), [[0, 6], [1, 2], [2, 0]])

  await page.mouse.move(x, y)
}
