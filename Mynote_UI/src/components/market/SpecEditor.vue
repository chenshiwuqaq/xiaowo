<script setup lang="ts">
import AppSelect from '@/components/common/AppSelect.vue'
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { host, types, noteLabels, operations, step, sample, uid, example, type Spec, type Step, type Tool, type Field } from '@/api/composition'
import { post } from '@/api/http'

const props=defineProps<{flow:boolean; self?:string}>()
const spec=defineModel<Spec>({required:true})
const template=defineModel<string>('template',{required:true})
const tools=ref<Tool[]>([])
const query=ref(''), filter=ref(''), show=ref(false), op=ref('trim')
const resultBox=ref<HTMLElement>()
const test=ref(sample), preview=ref(''), area=ref<HTMLTextAreaElement>()
const modelPreview=computed(()=>template.value.replace(/\{\{([\w.-]+)}}/g,(_,key:string)=>{
  const [group,id]=key.split('.')
  if(group==='var')return '〔'+(spec.value.variables[id!]?spec.value.variables[id!]!.target.name+' · '+spec.value.variables[id!]!.label:'缺少变量')+'〕'
  if(group==='input')return '〔'+(spec.value.inputs.find(x=>x.key===id)?.label??'缺少输入')+'〕'
  return key==='selected'||key==='selection'?test.value:'〔'+(noteLabels[key]??key)+'〕'
}))
onMounted(async()=>{
  try {tools.value=(await host.catalog()).filter(t=>t.enabled&&t.connected&&t.target.pluginId!==props.self)}
  catch(e){ElMessage.error((e as Error).message)}
})
watch([spec,test],()=>preview.value='',{deep:true})
const available=computed(()=>tools.value.filter(t=>!['legacy','flow'].includes(t.kind)
  && !(t.kind==='js'&&t.access.some(k=>['storage','note.read','selection.read'].includes(k)))
  && !(t.kind==='prompt'&&t.access.some(k=>!['selected','selection'].includes(k)))
  && t.inputs.every(f=>types[f.type])))
const typeOptions = Object.entries(types).map(([value,label]) => ({ value,label }))
const operationOptions = Object.entries(operations).map(([value,label]) => ({ value,label }))
const toolOptions = computed(() => available.value.map(t => ({
  value: t.runtime,
  label: t.target.name + ' · ' + t.author,
  hint: [t.model && '模型', t.outbound && '外发确认'].filter(Boolean).join(' · '),
})))
const matches=computed(()=>tools.value.flatMap(t=>t.outputs.filter(f=>
  (!filter.value||f.type===filter.value)&&[t.author,t.target.name,f.label,f.description].join(' ').toLowerCase().includes(query.value.toLowerCase()))
  .map(f=>({t,f}))))
function insert(path:string){
  const el=area.value
  if(!el)return
  if(template.value==='{{selected}}' && path!=='selected')el.select()
  const token='{{'+path+'}}'
  el.setRangeText(token,el.selectionStart,el.selectionEnd,'end')
  template.value=el.value
  el.focus()
}
function choose(t:Tool,f:Field) {
  const variables=spec.value.variables
  const id=Object.keys(variables).find(k=>variables[k]?.target.pluginId===t.target.pluginId && variables[k]?.target.toolKey===t.target.toolKey&&variables[k]?.outputKey===f.key)??uid()
  variables[id]={target:t.target,label:f.label,type:f.type,outputKey:f.key}
  if(!props.flow) insert('var.'+id)
  else ElMessage.success('已加入输入选项，请在步骤中选择')
}
async function replaceSteps(useExample:boolean){
  const current=spec.value
  if((current.steps.length>1 || current.outputs.length || current.steps.some(s=>s.label||s.target||s.arg)) &&
    !await ElMessageBox.confirm('将替换当前步骤和输出声明。已保存的版本在再次保存前保持不变。','替换工作流步骤？',
      {confirmButtonText:'替换',cancelButtonText:'取消'}).then(()=>true,()=>false))return
  spec.value={...current,steps:useExample?example().steps:[step('source')],outputs:[]}
}
function removeVariable(id:string){
  delete spec.value.variables[id]
  if(!props.flow)template.value=template.value.replaceAll('{{var.'+id+'}}','')
}
function removeInput(index:number){
  const [field]=spec.value.inputs.splice(index,1)
  if(!props.flow&&field)template.value=template.value.replaceAll('{{input.'+field.key+'}}','')
}
function input(){
  spec.value.inputs.push({key:uid(),label:'',required:true,type:'text'})
}
function output(){
  spec.value.outputs.push({key:uid(),label:'',type:'text',source:'text',open:false,required:true})
}
function target(s:Step) {
  return available.value.find(t=>t.target.pluginId===s.target?.pluginId&&t.target.toolKey===s.target?.toolKey&&t.target.major===s.target?.major)
}
function bindTool(s:Step,i:number,runtime:string){
  const t=available.value.find(t=>t.runtime===runtime)
  s.target=t?.target
  s.bind={}
  if(t?.inputs.length===1&&t.inputs[0]?.type==='text')s.bind[t.inputs[0].key]=step('source',spec.value.steps[i-1]).bind.text!
}
function options(i:number,outputsOnly=false){
  const options:{value:string;label:string;type:string}[]=[]
  if(!outputsOnly){
    for(const [path,label] of Object.entries(noteLabels)) if(path!=='selection')options.push({value:path,label,type:'text'})
    for(const f of spec.value.inputs)options.push({value:'input.'+f.key,label:'输入 · '+f.label,type:f.type})
    for(const [id,v] of Object.entries(spec.value.variables))options.push({value:'var.'+id,label:v.target.name+' · '+v.label,type:v.type})
  }
  spec.value.steps.slice(0,i).forEach((s,n)=>{
    const path='step.'+s.stepId+'.'
    const label='第 '+(n+1)+' 步 · '+(s.label||s.target?.name||operations[s.op])
    options.push({value:path+'text',label:label+' · 文本',type:'text'})
    for(const f of target(s)?.outputs??[])if(f.key!=='text')options.push({value:path+f.key,label:label+' · '+f.label,type:f.type})
  })
  return options
}
function move(i:number,d:number) {
  const list=spec.value.steps
  const current=list[i]!
  list.splice(i,1)
  list.splice(i+d,0,current)
}
function copy(i:number){
  const s:Step=JSON.parse(JSON.stringify(spec.value.steps[i]))
  spec.value.steps.splice(i+1,0,{...s,stepId:uid()})
}
async function remove(s:Step,i:number){
  const prefix='step.'+s.stepId+'.'
  const affected=spec.value.steps.flatMap((a,n)=>Object.values(a.bind).some(k=>k.startsWith(prefix))?['第 '+(n+1)+' 步']:[])
  affected.push(...spec.value.outputs.filter(f=>f.source?.startsWith(prefix)).map(f=>f.label))
  if(affected.length && !await ElMessageBox.confirm(affected.join('、')+' 仍引用这一步，删除后需重新绑定。','确认删除步骤').then(()=>true,()=>false))return
  spec.value.steps.splice(i,1)
}
async function trial(i:number){
  try{
    preview.value=await post<string>('/ai/tools/trial',{steps:spec.value.steps.slice(0,i+1),sample:test.value})
    await nextTick();resultBox.value?.scrollIntoView({block:'center'})
  }catch(e){ElMessage.error((e as Error).message)}
}
function setSource(f:Field,source:string){
  f.source=source
  f.type=options(spec.value.steps.length,true).find(o=>o.value===f.source)?.type??'text'
}
</script>
<template>
<div class="builder">
  <template v-if="flow">
    <div class="intro">
      <strong>快捷工作流</strong>
      <p>把常用的笔记操作按顺序排好，下次点一次就能完成。试试选中读书摘录，去掉重复行，加上小标题，再预览结果。</p>
      <div class="row"><button type="button" class="btn btn--sm" @click="replaceSteps(true)">试用「整理读书摘录」</button>
        <button type="button" class="btn btn--sm" @click="replaceSteps(false)">从空白开始</button></div>
    </div>
  </template>
  <template v-else>
    <strong>用户模板</strong>
    <textarea ref="area" v-model="template" class="field" rows="4" placeholder="请输入处理要求或插入变量"></textarea>
    <span class="muted">默认只读选区，未选中时暂停。仅将下方预览中指定的内容交给模型。</span>
  </template>
  <div class="row">
    <button type="button" class="btn btn--sm" @click="show=!show">{{show?'收起变量':'插入变量'}} {{show?'−':'＋'}}</button>
    <button type="button" class="btn btn--sm" @click="input">＋ 运行时输入</button>
  </div>
  <div v-if="show" class="box">
    <template v-if="!flow">
      <strong>笔记内容</strong>
      <div class="row"><button v-for="(name,key) in noteLabels" :key="key" class="btn btn--sm" type="button" @click="insert(String(key))">{{name}}</button></div>
    </template>
    <strong>已安装插件</strong>
    <div class="row"><input v-model="query" class="field grow" placeholder="搜索插件、作者或变量">
      <AppSelect v-model="filter" aria-label="变量类型" :options="[{ value: '', label: '全部类型' }, ...typeOptions]" /></div>
    <div class="choices">
      <button v-for="{t,f} in matches" :key="t.runtime+f.key" type="button" class="choice" @click="choose(t,f)">
        {{t.target.name}} · {{f.label}} <small>{{t.author}} · {{types[f.type]}} {{f.description}}</small>
      </button>
      <p v-if="!matches.length" class="muted">没有匹配的开放字段。请检查安装、启用状态和服务连接。</p>
    </div>
  </div>
  <div v-for="(v,k) in spec.variables" :key="k" class="row">
    <span class="grow">{{v.target.name}} · {{v.label}} · {{types[v.type]}}</span>
    <button v-if="!flow" type="button" class="btn btn--sm" @click="insert('var.'+k)">插入</button>
    <button type="button" class="btn btn--sm" @click="removeVariable(k)">移除</button>
  </div>
  <div v-for="(f,i) in spec.inputs" :key="f.key" class="box">
    <div class="row">
      <input v-model="f.label" required class="field grow" placeholder="输入名称，如目标语言">
      <AppSelect :model-value="f.type" aria-label="输入类型" :options="typeOptions"
        @update:model-value="f.type=String($event); delete f.initial" />
      <label><input v-model="f.required" type="checkbox"> 必填</label>
      <button v-if="!flow" type="button" class="btn btn--sm" @click="insert('input.'+f.key)">插入</button>
      <button type="button" class="btn btn--sm" @click="removeInput(i)">删除</button>
    </div>
    <input v-model="f.description" class="field" placeholder="输入说明">
    <AppSelect v-if="f.type==='boolean'" aria-label="默认值"
      :model-value="typeof f.initial === 'boolean' ? String(f.initial) : ''"
      :options="[{value:'',label:'无默认值'},{value:'true',label:'是'},{value:'false',label:'否'}]"
      @update:model-value="f.initial = $event === '' ? undefined : $event === 'true'" />
    <textarea v-else-if="f.type==='list'" class="field" :value="Array.isArray(f.initial)?f.initial.join('\n'):''" placeholder="默认值，每行一项" @input="f.initial=($event.target as HTMLTextAreaElement).value.split('\n')"></textarea>
    <input v-else v-model="f.initial" :type="f.type==='number'?'number':'text'" class="field" placeholder="个人默认值（发布时移除）">
  </div>
  <template v-if="flow">
    <div v-for="(s,i) in spec.steps" :key="s.stepId" class="box">
      <div class="row">
        <b>{{i+1}}</b><strong>{{operations[s.op]}}</strong>
        <input v-model="s.label" class="field grow" placeholder="步骤别名（可选）">
        <button type="button" class="btn btn--sm" :disabled="!i" title="上移" @click="move(i,-1)">↑</button>
        <button type="button" class="btn btn--sm" :disabled="i===spec.steps.length-1" title="下移" @click="move(i,1)">↓</button>
        <button type="button" class="btn btn--sm" @click="copy(i)">复制</button>
        <button type="button" class="btn btn--sm" @click="remove(s,i)">删除</button>
      </div>
      <template v-if="s.op==='call'">
        <AppSelect required :model-value="target(s)?.runtime" aria-label="已授权工具"
          :placeholder="s.target ? s.target.name+' · 请检查安装、授权或版本' : '选择已授权工具'"
          :options="toolOptions" @update:model-value="bindTool(s,i,String($event))" />
        <p v-if="target(s)?.kind==='picker'" class="muted">运行时选择文字。仅限本次整理，不支持模型、其他插件或开放输出。</p>
        <p v-if="target(s)?.outbound" class="muted">外发工具放在最后，核对目标和内容后才会发送。</p>
      </template>
      <label v-for="f in s.op==='call'?target(s)?.inputs:[{key:'text',label:'输入',type:'text',required:true}]" :key="f.key" class="row">
        {{f.label}}
        <AppSelect v-model="s.bind[f.key]" class="grow" :required="f.required"
          :aria-label="f.label" placeholder="选择输入" :options="options(i).filter(x=>x.type===f.type)" />
        <span v-if="s.bind[f.key]&&!options(i).some(o=>o.value===s.bind[f.key]&&o.type===f.type)" class="warning">请调整顺序或重新绑定</span>
      </label>
      <input v-if="['heading','keep','drop','starts','take','prefix','ai'].includes(s.op)" v-model="s.arg" class="field" required :placeholder="s.op==='heading'?'如 ## 读书摘录':'填写步骤参数'">
      <button type="button" class="btn btn--sm trial" @click="trial(i)">试运行到这一步</button>
    </div>
    <div class="row">
      <AppSelect v-model="op" class="grow" aria-label="步骤类型" :options="operationOptions" />
      <button type="button" class="btn btn--sm" @click="spec.steps.push(step(op,spec.steps.at(-1)))">＋ 添加步骤</button></div>
  </template>
  <details ref="resultBox" class="box" :open="!!preview"><summary>{{flow?'试运行 · 仅使用模拟选区':'模型输入预览 · 示例选区'}}</summary>
    <textarea v-model="test" class="field" rows="4"></textarea>
    <pre>{{flow?preview||'选择步骤试运行。模型和外部服务请保存后在笔记中试用。':modelPreview}}</pre>
  </details>
  <div class="row"><strong class="grow">对其他插件开放</strong><button type="button" class="btn btn--sm" @click="output">＋ 声明结果</button></div>
  <div v-for="(f,i) in spec.outputs" :key="f.key" class="box">
    <div class="row">
      <AppSelect class="grow" :model-value="f.source" aria-label="输出来源"
        :options="[{ value:'text', label:flow?'最终文本':'整段模型回复' }, ...options(spec.steps.length,true)]"
        @update:model-value="setSource(f,String($event))" />
      <label><input v-model="f.open" type="checkbox"> 允许其他插件引用</label>
      <button type="button" class="btn btn--sm" @click="spec.outputs.splice(i,1)">删除</button>
    </div>
    <div class="row"><input v-model="f.label" class="field grow" required placeholder="变量名称，如核心观点"><input v-model="f.description" class="field grow" placeholder="说明"></div>
  </div>
  <input v-if="spec.outputs.some(f=>f.open)&&(Object.keys(spec.variables).length||spec.steps.some(s=>s.target))" v-model="spec.purpose" class="field" required placeholder="请说明继续开放的来源与用途">
  <small class="muted">仅保存已勾选的结果，按当前笔记和输入隔离。纯文本会整段开放，请勿包含私人批注。</small>
</div>
</template>
<style scoped>
.builder,.box,.intro,.choices{display:grid;gap:10px;min-width:0}
.box,.intro{border:1px solid var(--brand-line);border-radius:var(--r-md);padding:12px}
.intro{background:var(--brand-soft);line-height:1.7}
.row{display:flex;gap:7px;align-items:center;flex-wrap:wrap;min-width:0}
.field{max-width:100%;min-width:0;width:auto}
.grow{flex:1 1 145px;min-width:0}
textarea.field{height:auto;line-height:1.6;width:100%;resize:vertical}
.choices{max-height:180px;overflow:auto;gap:3px}
.choice{display:flex;flex-wrap:wrap;justify-content:space-between;border:0;border-radius:var(--r-md);background:var(--paper-muted);padding:9px;color:var(--ink);cursor:pointer;text-align:left}
.choice:hover,b{background:var(--brand-soft);color:var(--brand-text)}
b{border-radius:50%;width:24px;line-height:24px;text-align:center}
small,.muted{line-height:1.6;font-size:12px;color:var(--ink-3)}
.trial{justify-self:end}summary{cursor:pointer;color:var(--brand-text)}
pre{white-space:pre-wrap;overflow-wrap:anywhere;max-height:240px;overflow:auto}
.warning{color:var(--danger)}
</style>
