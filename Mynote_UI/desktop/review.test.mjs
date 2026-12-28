import test from 'node:test'
import assert from 'node:assert/strict'
import { reviewedText, diagramIds } from './review.ts'

const selection = '观察先于解释\n\n保留出处\n观察先于解释'
const anchor = { uid: 'a', rev: 9, content: selection + '\n私人备注', offset: 0, selection }
test('整理读书摘录仅在原版本确认后追加，保留选区外的个人备注', () => {
  const proposal = { text: '## 读书摘录\n- 观察先于解释\n- 保留出处' }
  assert.equal(reviewedText(anchor, anchor, proposal), anchor.content + '\n\n' + proposal.text + '\n')
  assert.equal(
    reviewedText(anchor, anchor, { ...proposal, original: selection }),
    proposal.text + '\n私人备注',
  )
  for (const patch of [{ uid: 'b' }, { rev: 10 }, { content: anchor.content + '新稿' }])
    assert.throws(() => reviewedText(anchor, { ...anchor, ...patch }, proposal))
  assert.throws(() => reviewedText({ ...anchor, offset: 1 }, anchor, { ...proposal, original: selection }))
  assert.throws(() => reviewedText(anchor, anchor, { ...proposal, original: '私人备注' }))
})
test('逻辑图使用全部选中项的云端编号，拒绝漏选与回收稿', () => {
  const a = { serverId: 82, deleted: false, title: '甲' }
  const b = { serverId: 46, deleted: false, title: '乙' }
  assert.deepEqual(diagramIds([a, b]), [82, 46])
  assert.throws(
    () =>
      diagramIds([
        { ...a, deleted: true },
        { ...b, serverId: null },
      ]),
    /甲（已回收）、乙（没有云端编号）/,
  )
})

test('追加结果不改变末尾空格、硬换行或空白行', () => {
  const original = { ...anchor, content: '未改动的 Markdown  \n\n\n' }
  assert.equal(reviewedText(original, original, { text: '附注' }), original.content + '附注\n')
})
