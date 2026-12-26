import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {example,migrate} from '../src/api/flow.ts'

for(const [name,expected] of Object.entries({
  agenda:['call','trim','unique','take','heading'],questions:['source','trim','keep','unique','number'],
  review:['call','ai'],digest:null,share:null,
}))test('XW/1 '+name,()=>{
  const {systemPrompt: code}=JSON.parse(readFileSync(new URL('../src/plugins/'+name+'.json',import.meta.url),'utf8'))
  const spec=migrate(code)
  if(!expected){assert.match(code,/\nfeishu$/);assert.equal(spec,undefined);return}
  assert.equal(spec.original,code)
  assert.deepEqual(spec.steps.map(s=>s.op),expected)
  if(name==='review')assert.equal(spec.steps[0].target.pluginId,'builtin-references')
  if(name==='agenda')assert.equal(spec.steps[0].target.pluginId,'builtin-tasks')
  for(const [i,s] of spec.steps.entries())if(i)assert.equal(s.bind.text,'step.'+spec.steps[i-1].stepId+'.text')
})
test('unsafe legacy operations never silently skipped',()=>{
  for(const s of ['unknown','take 0','ai a\nai b','ai a\nfeishu','trim foo'])assert.equal(migrate('#!xw/1\nnote\n'+s),undefined)
})
test('new sample keeps unique step IDs',()=>{
  const flow=example()
  assert.equal(new Set(flow.steps.map(s=>s.stepId)).size,5)
  assert.equal(flow.steps[0].bind.text,'selected')
})
