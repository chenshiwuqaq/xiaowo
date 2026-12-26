import type { Spec, Step } from './composition'
export const blank=():Spec=>({version:1,inputs:[],outputs:[],steps:[],variables:{}})
export const uid=()=> 'v'+Math.random().toString(36).slice(2,12)
export const flowMarker='#!xiaowo/flow-1'
export const types:Record<string,string>={text:'文本',number:'数字',boolean:'布尔值',list:'文本列表'}
export const noteLabels:Record<string,string>={
  selected:'当前选区（必选）',title:'当前标题',markdown:'原始 Markdown 全文',
  note:'笔记上下文（去格式，长文截断）',siblings:'同目录其他笔记摘要',selection:'旧版选区（可空）',
}
export const operations:Record<string,string>={
  source:'选取内容',trim:'去空行与首尾空白',unique:'按原顺序去重',heading:'添加标题',keep:'保留包含',drop:'排除包含',
  starts:'按行首筛选',take:'取前几行',sort:'按文字排序',reverse:'倒序',number:'编号',prefix:'添加前缀',
  call:'调用插件',preview:'预览结果',copy:'复制结果',insert:'确认插入',ai:'模型处理',
}
export const sample='观察先于解释\n\n保留出处\n观察先于解释'
export function step(op:string,prior?:Step,arg?:string):Step {
  return {op,stepId:uid(),arg,bind:op==='call'?{}:{text:prior?'step.'+prior.stepId+'.text':'selected'}}
}
export function example() {
  const spec=blank()
  for(const op of ['source','trim','unique','heading','preview'])
    spec.steps.push(step(op,spec.steps.at(-1),op==='heading'?'## 读书摘录':undefined))
  return spec
}
export function migrate(original:string):Spec|undefined {
  const [head,src,...lines]=original.trim().split(/\r?\n/).map(s=>s.trim()).filter(Boolean)
  if(head!=='#!xw/1'|| !src || lines.includes('feishu') || lines.length>24 || original.length>8192) return
  const spec=blank()
  spec.original=original
  if(src==='selection'||src==='note') spec.steps.push({...step('source'),bind:{text:src==='note'?'markdown':'selected'}})
  else {
    const name:Record<string,string>={tasks:'汇总待办',outline:'提取大纲',references:'参考文献',knowledge:'背景知识'}
    if(!name[src])return
    spec.steps.push({...step('call'),target:{pluginId:'builtin-'+src,name:name[src],toolKey:'main',major:1}})
  }
  let model=false
  for(const line of lines) {
    const [,op,arg]=line.match(/^(\w+)(?:\s+(.+))?$/)??[]
    if(!op||!operations[op]||['call','preview','source','copy','insert'].includes(op))return
    if(['heading','keep','drop','starts','take','prefix','ai'].includes(op)!==!!arg)return
    if(op==='take'&&!/^[1-9][0-9]{0,3}$/.test(arg!))return
    if(op==='ai'&&model)return
    if(op==='ai')model=true
    if(arg&&arg.length>2000)return
    spec.steps.push(step(op,spec.steps.at(-1),arg))
  }
  return spec
}
export function exampleValue(type?:string) {
  switch(type){
    case 'integer':case 'number':return '2'
    case 'boolean':return 'true'
    case 'list':case 'array':return '「观察」「出处」'
    default:return '「示例文本」'
  }
}
export function dependencies(spec?:Spec) {
  if(!spec)return []
  return [...Object.values(spec.variables).map(v=>v.target.name+' · '+v.label+' (v'+v.target.major+'.x)'),
    ...spec.steps.flatMap(s=>s.target?[s.target.name+' (v'+s.target.major+'.x)']:[])]
}
