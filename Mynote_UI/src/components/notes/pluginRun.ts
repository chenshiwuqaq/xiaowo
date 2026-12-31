import { ElMessageBox } from 'element-plus'
import { aiToolApi } from '@/api'
import { host, noteLabels, types, type Field, type Grant } from '@/api/composition'
import type { AiTool, AiToolRunResult, NoteSource } from '@/api/types'

export type PickRequest={runtime:string;consumer:string;step:string;message:string}
interface Request {
  action:'refresh'|'grant'|'inputs'|'pick'; consumer:string; step:string; message:string; runtime:string; name:string
  scopeKey:string; inputs:Field[]; expected:string; grant:Grant
}
interface Inspection {expected:string; scope:string; system:string; text:string; sources:string[]; access:string}
const options={cancelButtonText:'取消',customClass:'plugin-preview',closeOnClickModal:false,distinguishCancelAndClose:true}
async function confirm(message:string,title:string,confirmButtonText:string){
  return ElMessageBox.confirm(message,title,{...options,confirmButtonText}).then(()=>true,()=>false)
}
function parse(text:string,type:string) {
  if(type==='number'){
    if(!Number.isFinite(Number(text)))throw Error('请填写数字')
    return Number(text)
  }
  if(type==='boolean'){
    if(!['是','否','true','false'].includes(text))throw Error('请填写是或否')
    return text==='是'||text==='true'
  }
  return type==='list'?text.split('\n'):text
}
async function collect(fields:Field[],name:string,values:Record<string,unknown>) {
  for(const f of fields){
    const v=values[f.key]??f.initial
    const result=await ElMessageBox.prompt([f.description,types[f.type],f.required?'必填':'可选',f.type==='list'?'每行一项':''].filter(Boolean).join(' · '),
      name+' · '+f.label,{...options,confirmButtonText:'继续',inputType:'textarea',inputValue:Array.isArray(v)?v.join('\n'):String(v??''),
        inputValidator:(value:string)=>{
          if(!value?.trim())return f.required?'请填写'+f.label:true
          try{parse(value,f.type);return true}catch(e){return (e as Error).message}
        }}).catch(()=>null)
    if(!result)return false
    if(result.value?.trim())values[f.key]=parse(result.value,f.type)
    else delete values[f.key]
  }
  return true
}
export async function runPlugin(tool:AiTool,noteId:number|undefined,selection:string|undefined,args:Record<string,unknown>|undefined,
  ticket:string|undefined,until:string|undefined,valid:()=>boolean,remember:Record<string,unknown>,
  keep:(result:AiToolRunResult)=>void, sources?:NoteSource[], contextField?:string,
  choose?:(pick:PickRequest,valid:()=>boolean)=>Promise<string|undefined>) {
  const scopes:Record<string,Record<string,unknown>>={}
  const refreshed=new Set<string>()
  const picks:Record<string,string>=Object.create(null)
  let fields=tool.spec?.inputs??[]
  if(until && tool.spec){
    const steps=tool.spec.steps
    const used=new Set(steps.slice(0,steps.findIndex(s=>s.stepId===until)+1).flatMap(s=>Object.values(s.bind)))
    fields=fields.filter(f=>used.has('input.'+f.key))
  }
  if(fields.length && !await collect(fields,tool.name,remember))return
  let expected:string|undefined
  async function execute(id:string,parameters:Record<string,unknown>,root:boolean):Promise<AiToolRunResult|undefined>{
    const inspect=id.startsWith('user:')
    for(let i=0;i<80&&valid();i++){
      const params:Record<string,unknown>={args:parameters,expected,scopes,picks,until:root?until:undefined,ticket:root?ticket:undefined}
      if(root && sources && contextField) params.contextField=contextField
      const payload={id,noteId,selection,params,sources}
      let result=await aiToolApi.run({...payload,params:{...params,inspect}})
      if(!valid())return
      if(result.renderType==='required'){
        const r=result.data as Request
        expected=r.expected
        if(r.action==='pick'){
          const chosen=await choose?.(r,valid)
          if(!chosen||!valid())return
          picks[r.step]=chosen
        } else if(r.action==='grant'){
          if(!await confirm(r.message,'允许读取此字段？','允许引用')||!valid())return
          await host.grant(r.grant,true)
        } else if(r.action==='inputs'){
          const values={}
          if(!await collect(r.inputs,r.message,values))return
          scopes[r.scopeKey]=values
        } else {
          if(refreshed.has(r.runtime))throw Error('来源结果仍不可用，已停止，请重新核对笔记和输入')
          if(!await confirm(r.message,'需要来源结果','运行'+r.name)||!valid())return
          refreshed.add(r.runtime)
          const source=await execute(r.runtime,scopes[r.scopeKey]??{},false)
          if(!source)return
          keep(source)
        }
        continue
      }
      if(result.renderType==='inspect'){
        const r=result.data as Inspection
        expected=r.expected
        params.expected=expected
        params.scope=r.scope
        const access=r.access.split(' · ').map(k=>noteLabels[k]??k).join(' · ')
        const scope=sources ? '仅使用勾选的 '+sources.length+' 篇笔记。'+access
          .replace('同目录其他笔记摘要','勾选笔记摘录').replace('当前标题','各篇标题')
          .replace('选区','勾选内容').replace('原始正文','勾选正文') : access
        const message=[scope,...r.sources,r.system?'系统提示词\n'+r.system:'',r.text?'用户输入\n'+r.text:''].filter(Boolean).join('\n\n')
        if((r.text||r.sources.length||/模型|外部|联网|同目录/.test(access))&&
            !await confirm(message,r.text?'模型输入预览':'工作流读取范围','确认运行'))return
        if(!valid())return
        result=await aiToolApi.run(payload)
        if(result.renderType==='required')throw Error('处理条件已变化，请重新运行')
      }
      if(!valid())return
      if(result.renderType==='preview'){
        const r=result.data as {destination:string;text:string;confirmation:string;previous?:string}
        if(r.previous)keep({toolId:id,renderType:'text',data:{text:r.previous,insertable:false}})
        if(!await confirm(r.text,'确认外发 · '+r.destination,'确认发送')||!valid())return
        result=await aiToolApi.run({...payload,params:{...params,confirmation:r.confirmation}})
        if(result.renderType==='required')throw Error('授权或输入已变化，请重新预览')
      }
      return valid()?result:undefined
    }
  }
  const inputs=Object.fromEntries(fields.filter(f=>f.key in remember).map(f=>[f.key,remember[f.key]]))
  return execute(tool.id,args??inputs,true)
}
