import test from 'node:test'
import assert from 'node:assert/strict'
import { aiPreferences, modelGroups, pauseDelay, predictionDelay, predictionFailed, predictionInput, takePredictionSlot } from '../src/utils/aiPreferences.ts'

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
  for (const mark of '。！？；，,.!?;') assert.equal(pauseDelay('正文' + mark),800)
  assert.equal(pauseDelay('。继续写'),1500)
})

test('only committed writing with enough context starts the timer', () => {
  for (const type of ['insertText','insertFromComposition','insertParagraph']) {
    assert.equal(predictionInput(type, '窗外的雨，'), true)
    assert.equal(predictionInput(type, '窗外，…… '), false)
  }
  for (const type of ['insertFromPaste','deleteContentBackward','historyUndo','insertFromDrop']) {
    assert.equal(predictionInput(type,'窗外的雨，'), false)
  }
})

test('sliding quota expires each request independently', () => {
  for (let i=0; i<6; i++) assert.equal(takePredictionSlot(1,i*4000),true)
  assert.equal(takePredictionSlot(1,59999),false)
  assert.equal(takePredictionSlot(1,60000),true)
  assert.equal(predictionDelay(1,61000),3000)
  assert.equal(takePredictionSlot(1,63999),false)
  assert.equal(takePredictionSlot(1,64000),true)
  predictionFailed(1,64500)
  assert.equal(predictionDelay(1,65500),29000)
  assert.equal(takePredictionSlot(1,94500),true)
  assert.equal(takePredictionSlot(2,60999),true)
})
