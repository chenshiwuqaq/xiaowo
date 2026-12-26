import test from 'node:test'
import assert from 'node:assert/strict'
import { clampFontSize, EDITOR_FONTS, editorFont, fontWheel } from '../src/utils/editorFonts.ts'

test('the font menu preserves old settings and resolves each preview to its editor font', () => {
  assert.equal(new Set(EDITOR_FONTS.map(f => f.key)).size, EDITOR_FONTS.length)
  for (const key of ['sans', 'serif', 'kai', 'round', 'mono', 'mashan', 'xiaowei', 'kuaile']) {
    assert.equal(editorFont(key).key, key)
  }
  for (const font of EDITOR_FONTS) assert.equal(editorFont(font.key), font)
  assert.equal(editorFont('unknown').key, 'sans')
})

test('font size is a whole number within the account limits', () => {
  assert.deepEqual([0, 12, 16.9, 24, 30, NaN].map(clampFontSize), [12, 12, 17, 24, 24, 16])
})

test('wheel steps handle mice, line units and small trackpad deltas', () => {
  const step = fontWheel()
  const roll = (deltaY, timeStamp, deltaMode = 0) => step({ deltaY, timeStamp, deltaMode })
  assert.equal(roll(-120, 0), 1)
  assert.equal(roll(120, 10), -1)
  assert.equal(roll(-3, 20, 1), 1)
  assert.equal(roll(25, 40), 0)
  assert.equal(roll(-25, 50), 0)
  assert.equal(roll(-15, 60), 1)
  assert.equal(roll(25, 70), 0)
  assert.equal(roll(25, 500), 0)
})
