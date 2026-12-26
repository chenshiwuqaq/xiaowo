import test from 'node:test'
import assert from 'node:assert/strict'
import {registerHooks} from 'node:module'

// Keep the production run loop intact. Replace only the HTTP client and dialog boundary.
const mockUrl='data:text/javascript,'+encodeURIComponent(
  'export const ElMessageBox={}, aiToolApi={}, host={}, types={}, noteLabels={}'
)
const {ElMessageBox,aiToolApi,host}=await import(mockUrl)
const hooks=registerHooks({
  resolve(specifier,context,next) {
    return ['element-plus','@/api','@/api/composition'].includes(specifier)
      ? {url:mockUrl,shortCircuit:true} : next(specifier,context)
  },
})
const {runPlugin}=await import('../src/components/notes/pluginRun.ts')
hooks.deregister()

const ok=text=>({renderType:'text',data:{text}})
const preview={renderType:'preview',data:{previous:'整理结果',text:'参数',confirmation:'approve',destination:'模拟服务'}}
const refresh={renderType:'required',data:{action:'refresh',runtime:'user:a',name:'摘录分析',expected:'v1'}}
const inspect={renderType:'inspect',data:{sources:[],text:'选区内容',system:'要求',scope:'same',expected:'v1',access:'选区'}}
async function scenario(responses,choices,{tool={},until,valid=()=>true}={}){
  const requests=[],kept=[],dialogs=[]
  ElMessageBox.confirm=async(message,title)=>{
    dialogs.push([message,title])
    if(!choices.shift())throw Error('cancel')
  }
  ElMessageBox.prompt=async()=>{throw Error('unexpected input')}
  aiToolApi.run=async payload=>{
    requests.push(structuredClone(payload))
    assert.ok(responses.length,'unexpected request')
    return responses.shift()
  }
  host.grant=async()=>assert.fail('unexpected grant')
  const result=await runPlugin({id:'user:b',name:'复习问题',...tool},1,'观察',undefined,undefined,until,valid,{},r=>kept.push(r))
  return {requests,kept,dialogs,result}
}
test('取消刷新不会执行来源或下游',async()=>{
  const {requests,result}=await scenario([refresh],[false])
  assert.equal(requests.length,1)
  assert.equal(requests[0].params.inspect,true)
  assert.equal(result,undefined)
})
test('确认刷新后各执行一次，模型预览和正文修订一致',async()=>{
  const {requests,result,dialogs}=await scenario([refresh,inspect,ok('观点'),inspect,ok('问题')],[true,true,true])
  assert.deepEqual(requests.filter(r=>!r.params.inspect).map(r=>r.id),['user:a','user:b'])
  assert.ok(requests.slice(1).every(r=>r.params.expected==='v1'))
  assert.ok(dialogs[1][0].includes('选区内容'))
  assert.equal(result.data.text,'问题')
})
test('取消外发保留可复制的整理结果',async()=>{
  const {requests,kept,result}=await scenario([preview],[false])
  assert.equal(requests.length,1)
  assert.equal(kept[0].data.text,'整理结果')
  assert.equal(result,undefined)
})
test('确认外发只提交一次确认，未自动重试',async()=>{
  const {requests,result}=await scenario([preview,ok('已接收')],[true])
  assert.deepEqual(requests.map(r=>r.params.confirmation),[undefined,'approve'])
  assert.equal(result.data.text,'已接收')
})
test('单步试运行不索取后面步骤才需要的参数',async()=>{
  const spec={inputs:[{key:'later',type:'text',required:true}],steps:[{stepId:'a',bind:{text:'selected'}},{stepId:'b',bind:{text:'input.later'}}]}
  const {requests,result}=await scenario([ok('观察')],[],{tool:{spec},until:'a'})
  assert.equal(requests[0].params.until,'a')
  assert.equal(result.data.text,'观察')
})
