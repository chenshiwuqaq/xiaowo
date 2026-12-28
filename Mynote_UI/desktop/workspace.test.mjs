import test from 'node:test'
import assert from 'node:assert/strict'
import { noteLabel, serviceLabel } from './syncState.ts'
import { onPage, organize } from './batch.ts'
import { editorControls } from '../src/components/notes/editorControls.ts'
import { merge } from '../src/sync/merge.ts'

test('旧服务、只读 v1、关闭上传及有效回执各自显示正确状态', () => {
  const old = { protocol: 0, online: true }
  const v1 = { ...old, protocol: 1, complete: true }
  const active = { ...v1, canPush: true, writable: true }
  assert.equal(noteLabel({ kind: 'edit', copies: '2→99' }, old), '已存本机 · 网页原文未更新')
  assert.equal(serviceLabel(v1), '服务暂未开放写入')
  assert.equal(serviceLabel({ ...v1, canPush: true }), '本账号自动上传已关闭')
  assert.equal(noteLabel({ kind: 'confirmed' }, active), '已同步')
  for (const kind of [
    'edit',
    'create',
    'trash',
    'conflict',
    'incoming',
    'asset',
    'retry',
    'missing',
    'downloaded',
  ])
    assert.notEqual(noteLabel({ kind }, active), '已同步')
  for (const state of [{ online: false }, { expired: true }, { complete: false }])
    assert.notEqual(noteLabel({ kind: 'confirmed' }, { ...active, ...state }), '已同步')
})
test('51 篇翻页、筛选与切号不串选，冲突不阻塞其他篇', async () => {
  const rows = Array.from({ length: 51 }, (_, id) => ({ id, uid: 'A' + id, rev: 1, title: '同名' }))
  const selected = rows.slice(0, 50)
  assert.deepEqual(onPage(rows.slice(50), selected), [])
  assert.deepEqual(onPage([{ ...rows[1], uid: 'B1' }], selected), [])
  const seen = []
  const results = await organize(onPage(rows.slice(3, 7), selected), async (n) => {
    seen.push(n.id)
    if (n.id === 4) throw Error('冲突')
  })
  assert.deepEqual(seen, [3, 4, 5, 6])
  assert.deepEqual(
    results.filter((n) => n.error).map((n) => n.id),
    [4],
  )
})
test('独立工具栏、字数与离线编辑操作', () => {
  const a = editorControls(),
    b = editorControls()
  assert.notEqual(a.toolbar, b.toolbar)
  for (const key of ['line', 'inline-code', 'undo', 'redo', 'fullscreen', 'edit-mode', 'both'])
    assert.ok(a.toolbar.includes(key))
  assert.equal(a.counter.enable, true)
})
test('规范图片地址下独立修改标题和图片下方正文', () => {
  const base = {
    title: '旧',
    content: '![图](/upload/image/1.png)\n原文',
    top: false,
    deleted: false,
    folderId: '0',
    tagNames: [],
    noteType: 1,
  }
  const remote = { ...base, content: base.content.replace('原文', '网页修改') }
  const result = merge(base, { ...base, title: '新标题' }, remote)
  assert.deepEqual(result.conflicts, [])
  assert.deepEqual(result.fields, { ...remote, title: '新标题' })
})
