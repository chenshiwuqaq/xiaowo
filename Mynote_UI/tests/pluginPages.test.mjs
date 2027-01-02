import test from 'node:test'
import assert from 'node:assert/strict'
import { pluginPages } from '../src/components/notes/pluginPages.ts'

const entries = [
  { surface: 'library', context: 'none', page: 'inbox' },
  { surface: 'toolbar', context: 'note', page: 'inbox' },
  { surface: 'toolbar', context: 'multiple', page: 'batch' },
  { surface: 'selection', context: 'selection', page: 'translate' },
  { surface: 'workflow', context: 'none', page: 'private' },
]
const release = { installed: true, enabled: true, manifest: { platform: { entries } } }
const context = { noteId: 12, selection: '文本', multiple: false }

test('独立入口无需当前笔记，去重并排除工作流、停用和未安装版本', () => {
  assert.deepEqual(pluginPages(release), ['inbox'])
  assert.deepEqual(pluginPages(release, context), ['inbox', 'translate'])
  assert.deepEqual(pluginPages({ ...release, enabled: false }, context), [])
  assert.deepEqual(pluginPages({ ...release, installed: false }, context), [])
})

test('多选与选区入口仍受上下文约束', () => {
  assert.deepEqual(pluginPages(release, { ...context, multiple: true }), ['inbox', 'batch'])
  assert.deepEqual(pluginPages(release, { ...context, selection: '  ' }), ['inbox'])
  assert.deepEqual(pluginPages(release, { ...context, noteId: null }, false), [])
})
