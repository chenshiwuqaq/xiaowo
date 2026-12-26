import test from 'node:test'
import assert from 'node:assert/strict'
import { aiPreferences, modelGroups, pauseDelay, takePredictionSlot } from '../src/utils/aiPreferences.ts'

test('existing plugin settings never opt users into automatic predictions', () => {
  for (const raw of [null, '', 'invalid', '{"1":{"references":true}}', '{"automatic":"true"}']) {
    assert.deepEqual(aiPreferences(raw), {toolbar:true, automatic:false, models:{}})
  }
  const prefs = aiPreferences('{"automatic":true,"toolbar":false,"models":{"polish":2,"expand":3,"ext:1":4}}')
  assert.deepEqual(prefs, {automatic:true, toolbar:false, models:{polish:2,expand:3}})
  const ids = modelGroups.flatMap(group => Object.keys(group.items))
  assert.equal(new Set(ids).size,15)
})

test('a punctuation mark replaces the long delay', () => {
  for (const mark of '。！？；，,.!?;') assert.equal(pauseDelay('正文' + mark),600)
  assert.equal(pauseDelay('。继续写'),1500)
})

test('sliding quota expires each request independently', () => {
  for (let i=0; i<10; i++) assert.equal(takePredictionSlot(1,i*1000),true)
  assert.equal(takePredictionSlot(1,59999),false)
  assert.equal(takePredictionSlot(1,60000),true)
  assert.equal(takePredictionSlot(1,60999),false)
  assert.equal(takePredictionSlot(2,60999),true)
})
