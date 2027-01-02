import test from 'node:test'
import assert from 'node:assert/strict'
import { mailUpdates } from '../src/components/market/mailUpdates.ts'

test('首屏和切换账号建立基线，删除、重复刷新不重复提醒', () => {
  const initial = mailUpdates(undefined, [{uid: 12}, {uid: 10}])
  assert.deepEqual(initial, {latest: 12, arrivals: []})
  assert.deepEqual(mailUpdates(initial.latest, [{uid: 10}]), initial)
  const next = mailUpdates(initial.latest, [{uid: 16}, {uid: 15}])
  assert.deepEqual(next, {latest: 16, arrivals: [16, 15]})
  assert.deepEqual(mailUpdates(next.latest, [{uid: 16}]).arrivals, [])
  assert.deepEqual(mailUpdates(undefined, [{uid: 100}]).arrivals, [])
})

test('空收件箱收到第一封邮件也会提醒', () => {
  const empty = mailUpdates(undefined, [])
  assert.deepEqual(mailUpdates(empty.latest, [{uid: 5}]).arrivals, [5])
})
