import test from 'node:test'
import assert from 'node:assert/strict'
import {registerHooks} from 'node:module'
import {source,draftText} from '../src/components/notes/noteSources.ts'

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
async function scenario(responses,choices,{tool={},until,valid=()=>true,sources,contextField,choose}={}){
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
  const result=await runPlugin({id:'user:b',name:'复习问题',...tool},sources?undefined:1,sources?undefined:'观察',
    undefined,undefined,until,valid,{},r=>kept.push(r),sources,contextField,choose)
  return {requests,kept,dialogs,result}
}
test('预览、刷新来源、运行和外发确认使用同一批勾选笔记',async()=>{
  const sources=[source({id:2,revision:'7',title:'甲'}),source({id:3,revision:'1'})]
  const {requests,dialogs}=await scenario([refresh,inspect,ok('观点'),inspect,preview,ok('完成')],[true,true,true,true],{sources})
  assert.equal(requests.length,6)
  for(const r of requests){
    assert.deepEqual(r.sources,[{id:2,revision:'7'},{id:3,revision:'1'}])
    assert.equal(r.noteId,undefined)
    assert.equal(r.selection,undefined)
  }
  assert.match(dialogs[1][0],/勾选的 2 篇/)
})
test('本机稿按篇保留首尾，改写不允许截断，扩展仅指定目标参数',async()=>{
  const text='开头'+'🍂'.repeat(31000)+'结尾'
  const content=draftText(text,false,50)
  assert.ok(content.length<=4800 && content.isWellFormed() && /^开头.*省略.*结尾$/.test(content))
  assert.throws(()=>draftText(text,true,1))
  const sources=[source({id:4,revision:'1',title:'本机',content})]
  const {requests}=await scenario([preview,ok('完成')],[true],{tool:{id:'ext:1:review'},sources,contextField:'text'})
  for(const r of requests){
    assert.equal(r.params.contextField,'text')
    assert.deepEqual(r.sources,[{title:'本机',content}])
    assert.deepEqual(r.params.args,{})
  }
})
test('工作流暂停时只传一次性选择编号，取消后停止',async()=>{
  const pick={renderType:'required',data:{action:'pick',runtime:'pick:1:files',step:'s1',expected:'v1'}}
  const result=await scenario([pick,inspect,ok('整理')],[true],{choose:async()=> 'ticket'})
  assert.deepEqual(result.requests[2].params.picks,{s1:'ticket'})
  assert.equal(result.requests[1].params.expected,'v1')
  const canceled=await scenario([pick],[],{choose:async()=> undefined})
  assert.equal(canceled.requests.length,1)
})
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
