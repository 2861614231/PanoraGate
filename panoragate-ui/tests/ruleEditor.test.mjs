import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { test } from 'node:test'
import { createRenderer, h, nextTick, ref } from 'vue'
import { compileScript, parse } from 'vue/compiler-sfc'
import { dictionaryOptions, dictionaryTypes } from '../src/views/fortress/rules/ruleCatalog.js'

const require = createRequire(import.meta.url)
const { ElRadioGroup, ElRadioButton, ID_INJECTION_KEY } = require('element-plus')
const file = new URL('../src/views/fortress/rules/RuleEditor.vue', import.meta.url)
const { descriptor } = parse(readFileSync(file, 'utf8'), { filename: file.pathname })
const { content } = compileScript(descriptor, { id: 'rule-editor-test', inlineTemplate: true })
const editorSource = content.replace(/from ['"]([^'"]+)['"]/g, (statement, specifier) => {
  if (specifier === './RuleAuditorPicker.vue') return 'from "data:text/javascript,export default { render() { return null } }"'
  const path = specifier.startsWith('.') ? new URL(`${specifier}.js`, file).href : import.meta.resolve(specifier)
  return `from ${JSON.stringify(path)}`
})
const { default: RuleEditor } = await import(`data:text/javascript;base64,${Buffer.from(editorSource).toString('base64')}`)
const fixture = JSON.parse(readFileSync(new URL('./fixtures/ruleDictionaries.json', import.meta.url), 'utf8'))
const dictionaries = Object.fromEntries(Object.entries(dictionaryTypes).map(([key, type]) => [key, dictionaryOptions(key, fixture[type])]))

function hostNode(type, text) {
  return { type, text, props: {}, children: [], listeners: {}, querySelectorAll: () => [],
    addEventListener(name, handler) { this.listeners[name] = handler } }
}

function remove(node) {
  if (!node.parent) return
  node.parent.children.splice(node.parent.children.indexOf(node), 1)
  node.parent = undefined
}

const renderer = createRenderer({
  createElement: hostNode,
  createText: text => hostNode('#text', text),
  createComment: text => hostNode('#comment', text),
  setText: (node, text) => { node.text = text },
  setElementText: (node, text) => { node.text = text; node.children = [] },
  patchProp: (node, key, previous, value) => { node.props[key] = value; if (key === 'value') node._value = value },
  parentNode: node => node.parent,
  nextSibling: node => node.parent?.children[node.parent.children.indexOf(node) + 1],
  insert(node, parent, anchor) {
    remove(node)
    parent.children.splice(anchor ? parent.children.indexOf(anchor) : parent.children.length, 0, node)
    node.parent = parent
  },
  remove
})

function descendants(node) { return [node, ...node.children.flatMap(descendants)] }

test('switching rule types replaces the configuration in the same render', async () => {
  const open = ref(false)
  const app = renderer.createApp({ render: () => h(RuleEditor, { modelValue: open.value, global: true, dictionaries }) })
  app.provide(ID_INJECTION_KEY, { prefix: 1, current: 0 })
  const errors = []
  app.config.errorHandler = error => errors.push(error.message)
  const components = new Set(Array.from(descriptor.template.content.matchAll(/<(el-[\w-]+)/g), match => match[1]))
  for (const name of components) {
    if (name === 'el-radio-group') app.component(name, ElRadioGroup)
    else if (name === 'el-radio-button') app.component(name, ElRadioButton)
    else app.component(name, (_props, { attrs, slots }) => h(name, attrs, slots.default?.()))
  }
  const container = hostNode('root')
  app.mount(container)
  try {
    open.value = true
    await nextTick()
    const hasField = label => descendants(container).some(node => node.type === 'el-form-item' && node.props.label === label)
    assert.ok(hasField('匹配方式') && hasField('适用协议'))

    for (const [type, field] of [['PASS', '最小长度'], ['CYCLE', '允许登录的星期'], ['DATE', '限制方式'], ['TIME', '允许登录的时间段'], ['COMMAND_WHITELIST', '匹配方式']]) {
      const radio = descendants(container).find(node => node.type === 'input' && node.props.value === type)
      assert.ok(radio, `Missing radio for ${type}`)
      radio.listeners.change()
      await nextTick()
      assert.deepEqual(errors, [], `Render failed when selecting ${type}`)
      assert.ok(hasField(field), `Missing ${field} when selecting ${type}`)
      assert.equal(hasField('匹配方式'), type === 'COMMAND_WHITELIST')
      assert.equal(hasField('适用协议'), type === 'COMMAND_WHITELIST')
    }
  } finally { app.unmount() }
})
