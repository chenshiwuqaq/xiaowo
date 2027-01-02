import test from 'node:test'
import assert from 'node:assert/strict'
import { registerHooks } from 'node:module'

const mock = 'data:text/javascript,' + encodeURIComponent('export const extensionApi={}, ElMessage={warning(){}}')
const { extensionApi } = await import(mock)
const hooks = registerHooks({
  resolve(name, context, next) {
    if (['@/api/extensions','element-plus'].includes(name)) return { url: mock, shortCircuit: true }
    return next(name === '../notes/pluginPages' ? name + '.ts' : name, context)
  },
})
const { createWindows: host } = await import('../src/components/market/pluginWindows.ts')
hooks.deregister()

const release = {id: 9, installed: true, enabled: true, manifest: {platform: {
  entries: [{surface:'library', context:'none', page:'home'}],
}}}
const flush = () => new Promise(resolve => setImmediate(resolve))

test('登录恢复仅打开已启用的独立浮窗，默认收起，不写回开关', async () => {
  const windows = host()
  const writes = []
  extensionApi.window = async (...args) => writes.push(args)
  extensionApi.windows = async () => [release, {...release,id:10,enabled:false}, {...release,id:11,installed:false}]
  await windows.restore(true)
  assert.equal(windows.items.value.length, 1)
  assert.equal(windows.find(9).collapsed,true)
  windows.open(release)
  assert.equal(windows.find(9).collapsed,false)
  await windows.restore(false)
  assert.equal(windows.items.value.length,0)
  assert.deepEqual(writes,[])
})

test('恢复期间手动关闭优先，快速开关按顺序保存', async () => {
  const windows = host()
  const writes = []
  let finish, restored
  extensionApi.windows = () => new Promise(resolve => { restored = resolve })
  extensionApi.window = async (id,open) => {
    writes.push(open)
    if (open) await new Promise(resolve => { finish = resolve })
  }
  const pending = windows.restore(true)
  windows.open(release)
  windows.close(9)
  restored([release])
  await pending
  assert.equal(windows.items.value.length,0)
  assert.deepEqual(writes,[true])
  finish()
  await flush()
  assert.deepEqual(writes,[true,false])
})

test('切换网站账号后丢弃旧请求返回的浮窗', async () => {
  const windows = host()
  let finish
  extensionApi.windows = () => new Promise(resolve => { finish = resolve })
  const old = windows.restore(true)
  extensionApi.windows = async () => [{ ...release,id: 12 }]
  await windows.restore(true)
  finish([release])
  await old
  assert.deepEqual(windows.items.value.map(w => w.release.id),[12])
})
