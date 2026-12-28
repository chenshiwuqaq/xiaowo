import test from 'node:test'
import assert from 'node:assert/strict'
import { merge } from './merge.ts'
const note = (content) => ({
  content,
  title: '测试',
  folderId: '0',
  noteType: 1,
  tagNames: [],
  deleted: false,
  top: false,
})
for (const [b, l, r, expected] of [
  ['甲\n\n中间\n\n乙', 'A\n\n中间\n\n乙', '甲\n\n中间\n\nB', 'A\n\n中间\n\nB'],
  ['室温 20 ℃，湿度 40%', '室温 23 ℃，湿度 40%', '室温 20 ℃，湿度 45%', '室温 23 ℃，湿度 45%'],
  ['', '加一句', '加一句', '加一句'],
  ['🧑‍🚀的日记', '猫的日记', '🧑‍🚀的随笔', '猫的随笔'],
])
  test('合并 ' + b, () => {
    const result = merge(note(b), note(l), note(r))
    assert.deepEqual(result.conflicts, [])
    assert.equal(result.fields.content, expected)
  })
test('只选择数字，保留无冲突文字', () => {
  const args = ['样本共 20 份', '样本共 25 份。', '新样本共 27 份'].map(note)
  assert.deepEqual(merge(...args).conflicts, [{ field: '正文', base: '20', local: '25', remote: '27' }])
  assert.equal(merge(...args, ['remote']).fields.content, '新样本共 27 份。')
})
for (const [b, l, r] of [
  ['甲', '甲A', '甲B'],
  ['甲\n\n甲', '乙\n\n甲', '甲\n\n丙'],
  ['~~~js\nx\n~~~', '', '~~~js\ny\n~~~'],
  ['20', '30', '25'],
])
  test('保守冲突 ' + b, () => assert.equal(merge(note(b), note(l), note(r)).conflicts.length, 1))
test('保留两段', () =>
  assert.equal(merge(note('旧稿'), note('甲'), note('乙'), ['both']).fields.content, '甲\n\n乙'))
test('删除遇到修改', () =>
  assert.equal(merge(note('x'), { ...note('x'), deleted: true }, note('y')).conflicts[0].field, '移入回收站'))
