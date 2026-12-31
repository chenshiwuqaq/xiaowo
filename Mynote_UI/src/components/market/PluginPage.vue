<script setup lang="ts">
import {computed,inject,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import type {Release} from '@/api/extensions'
import {getCode} from '@/api/http'
import {platform,disclosure,type Status,type Draft} from '@/api/platform'
import ExtensionArguments from '@/components/notes/ExtensionArguments.vue'
import PluginFiles from './PluginFiles.vue'
import PluginSave from './PluginSave.vue'
const props=defineProps<{release:Release;pages:string[];manage?:boolean;editor?:boolean;pick?:{consumer:string;step:string;message:string}}>()
const emit=defineEmits<{close:[];insert:[text:string];picked:[ticket:string]}>()
const m=props.release.manifest
const plan=m.platform!
const id=props.release.id
const pageId=ref(props.pages[0]!)
const page=computed(()=>plan.pages[pageId.value]!)
const binding=computed(()=>plan.tools.find(t=>t.id===page.value.tool)?.connection)
const service=computed(()=>binding.value?plan.services[binding.value]:undefined)
const state=ref<Status>()
const accounts=computed(()=>binding.value?state.value?.connections[binding.value]:undefined)
const active=computed(()=>accounts.value?.current)
const current=computed(()=>accounts.value?.accounts.find(a=>a.id===active.value))
const managing=ref(props.manage),login=ref(false),address=ref(''),secret=ref(''),issue=ref(''),busy=ref(false)
const previews=ref<Draft[]>([]),from=ref(''),detail=ref<Draft>()
type Row=Record<string,string|number|boolean>
const rows=ref<Row[]>([]),total=ref(0),number=ref(1),filter=ref('')
const matches=computed(()=>rows.value.filter(r=>[r[page.value.label],r[page.value.subtitle]].join(' ').toLowerCase().includes(filter.value.toLowerCase())))
const launch=inject<(nonce:string)=>Promise<void>>('plugin-launch')
let task:AbortController|undefined,timer:number|undefined
function cancel(){
  task?.abort()
  task=undefined
  busy.value=false
  secret.value=''
}
function clear(){
  rows.value=[]
  detail.value=undefined
  previews.value=[]
  filter.value=issue.value=address.value=secret.value=''
  total.value=0
}
function expired(){
  cancel()
  clear()
  login.value=true
  if(accounts.value)accounts.value.current=undefined
  issue.value='连接已失效，请重新连接后继续。'
}
onBeforeUnmount(()=>{cancel();clear();clearTimeout(timer)})
async function run(action:(signal:AbortSignal)=>Promise<void>){
  cancel()
  const op=task=new AbortController()
  issue.value=''
  busy.value=true
  try {await action(op.signal)}
  catch(e){
    if(op.signal.aborted)return
    if(service.value&&getCode(e)===404)expired()
    else issue.value=(e as Error).message
  }finally{if(task===op)cancel()}
}
async function call(tool:string,args:object,signal:AbortSignal,confirmed=false){
  const data=await platform.run<Record<string,unknown>>(id,'call',{tool,args,account:active.value,revision:state.value!.revision,confirmed},signal)
  signal.throwIfAborted()
  return data
}
async function list(signal:AbortSignal,n:number){
  const data=await call(page.value.tool,{page:n},signal)
  rows.value=data[page.value.items] as Row[]
  total.value=Number(data.total??rows.value.length)
  number.value=n
  filter.value=''
  detail.value=undefined
}
async function refresh(signal:AbortSignal){
  const next=await platform.status(id)
  signal.throwIfAborted()
  state.value=next
  clearTimeout(timer)
  if(current.value) timer=window.setTimeout(expired,Math.max(0,current.value.expires-Date.now()))
  login.value=!!service.value&&!active.value
  if(!login.value&&!managing.value&&page.value.type==='list')await list(signal,number.value)
}
function load(){return run(refresh)}
onMounted(load)
watch(pageId,()=>{clear();number.value=1;managing.value=false;void load()})
function connection(action:string,key?:string){
  const account=address.value
  const code=secret.value
  const popup=!launch&&['authorize','settings'].includes(action)?window.open('about:blank','_blank'):null
  if(popup)popup.opener=null
  void run(async signal=>{
    const send=(action:string,idValue?:string)=>platform.run<string|boolean>(id,'connection',{
      action,binding:binding.value,revision:state.value!.revision,id:idValue,
      ...(action==='connect'?{account,secret:code}:{})
    },signal)
    if(['switch','disconnect'].includes(action)){clear();number.value=1;clearTimeout(timer)}
    let value
    try{value=await send(action,key);signal.throwIfAborted()}
    catch(e){popup?.close();throw e}
    if(action==='settings'||action==='authorize'){
      const nonce=String(value)
      if(launch)await launch(nonce)
      else if(popup)popup.location.replace('/api/auth/plugin-start/'+encodeURIComponent(nonce))
      else throw Error('请允许此站点打开新标签页')
      if(action==='settings')return
      while(!signal.aborted){
        await new Promise(done=>setTimeout(done,1800))
        signal.throwIfAborted()
        if(await send('poll',nonce))break
      }
    }
    signal.throwIfAborted()
    clear()
    managing.value=action==='disconnect'
    await refresh(signal)
  })
}
function open(row:Row){
  const config=plan.pages[page.value.detail]!
  void run(async signal=>{
    const key=row[page.value.key]!
    const data=await call(config.tool,{[config.argument]:key},signal)
    from.value=config.tool
    detail.value={source:String(key),title:String(row[page.value.label]??'').slice(0,200),content:String(data[config.body])}
  })
}
function submit(args:Record<string,unknown>){
  if(service.value&&!confirm('发送以下字段至 '+service.value.destination+'？\n'+JSON.stringify(args,null,2)))return
  void run(async signal=>{
    const data=await call(page.value.tool,args,signal,true)
    from.value=page.value.tool
    detail.value={source:crypto.randomUUID(),title:page.value.title,content:String(data[page.value.body])}
  })
}
function share(text:string){
  if(!props.pick)return
  const {consumer,step}=props.pick
  void run(async signal=>{
    const ticket=await platform.run<string>(id,'pick',{consumer,step,text,page:pageId.value,
      account:active.value,revision:state.value!.revision},signal)
    signal.throwIfAborted()
    emit('picked',ticket)
  })
}
async function insert(text:string){
  await run(async signal=>{
    const next=await platform.status(id)
    signal.throwIfAborted()
    if(next.revision!==state.value?.revision || binding.value&&next.connections[binding.value]?.current!==active.value)throw Error('授权已变化，请重新预览')
    emit('insert',text)
  })
}
</script>
<template>
  <section class="plugin-page card stack">
    <header class="row">
      <button class="btn btn--sm" @click="emit('close')">‹ {{pick?'取消工作流':editor?'返回插件':'已安装'}}</button>
      <h2 class="grow">{{m.name}}</h2>
      <span v-if="current" class="chip">{{current.label}}</span>
      <button v-if="state" class="btn btn--sm" :disabled="busy" @click="managing=!managing;clear();load()">{{managing?'返回使用':'账号与权限'}}</button>
    </header>
    <nav v-if="pages.length>1" class="row">
      <button v-for="p in pages" :key="p" class="btn btn--sm" :class="{'btn--primary':p===pageId}" @click="pageId=p">{{plan.pages[p]?.title}}</button>
    </nav>
    <p v-if="busy" role="status">正在处理… <button class="btn btn--sm" @click="cancel">取消等待</button></p>
    <p v-if="issue" class="issue" role="alert">{{issue}} <button class="btn btn--sm" @click="load">重试</button></p>
    <template v-if="state">
      <section class="stack" v-if="managing">
        <h3>安装授权 · v{{m.version}}</h3>
        <p class="muted">{{release.authorName}} · {{state.grantedAt}}</p>
        <p class="plain">{{disclosure(m)}}</p>
        <div v-for="a in accounts?.accounts" class="row" :key="a.id">
          <strong>{{a.label}}</strong><small>{{a.id===active?'使用中':'已连接'}}</small>
          <button v-if="a.id!==active" class="btn btn--sm" :disabled="busy" @click="connection('switch',a.id)">切换账号</button>
          <button class="btn btn--sm" :disabled="busy" @click="connection('disconnect',a.id)">断开连接</button>
        </div>
        <button v-if="service&&!login" class="btn" @click="login=true">连接其他账号</button>
      </section>
      <form v-if="login&&service" class="stack connect" autocomplete="off" @submit.prevent="connection(service.auth==='oauth'?'authorize':'connect')">
        <h3>连接账号</h3>
        <p>{{service.operator}} · {{service.destination}}</p>
        <p class="muted">{{service.hint}} {{service.retention}}</p>
        <p class="plain">{{disclosure(m)}}</p>
        <template v-if="service.auth==='secretForm'">
          <label>账号或邮箱<input v-model.trim="address" class="field" required maxlength="254" autocomplete="off"></label>
          <label>授权码或 API 密钥<input v-model="secret" class="field" required maxlength="4096" type="password" autocomplete="new-password"></label>
          <small>仅交给以上服务验证，不交给插件脚本或模型。</small>
        </template>
        <div class="row">
          <button type="submit" class="btn btn--primary" :disabled="busy">{{service.auth==='oauth'?'登录并授权':'验证并连接'}}</button>
          <button v-if="service.settings" type="button" class="btn" :disabled="busy" @click="connection('settings')">前往{{m.name}}设置 ↗</button>
        </div>
      </form>
      <template v-else-if="!managing">
        <div v-if="pick&&previews.length" class="stack">
          <h3>{{pick.message}}</h3>
          <p>仅传递所选正文给当前工作流，不交给模型，不保存为变量。</p>
          <section v-for="(r,index) in previews" :key="index" class="stack">
            <strong>{{r.title}}</strong>
            <textarea class="field" rows="8" v-model="r.content" aria-label="工作流输入"></textarea>
            <button class="btn btn--primary" :disabled="busy||!r.content.trim()||r.content.length>100000" @click="share(r.content)">确认使用这份文字并继续</button>
            <small v-if="r.content.length>100000">请缩短到 10 万字以内</small>
          </section>
          <button class="btn" @click="previews=[]">重新选择</button>
        </div>
        <PluginSave v-else-if="previews.length" :items="previews" :plan="plan" :id="id" :account="active" :revision="state.revision" :from="from" :editor="editor" @back="previews=[]" @insert="insert" @expired="expired"/>
        <div v-else-if="detail" class="stack">
          <div class="row"><button class="btn btn--sm" @click="detail=undefined">返回</button><h3 class="grow">{{detail.title}}</h3>
            <button v-if="pick||plan.actions.some(a=>a.from===from)" class="btn btn--primary" @click="previews=[detail]">{{pick?'预览工作流输入':'存为笔记'}}</button>
          </div>
          <article class="plain body">{{detail.content}}</article>
        </div>
        <section v-else-if="page.type==='list'" class="stack">
          <div class="row"><h3>{{page.title}} · {{total}}</h3>
            <input class="field grow" type="search" placeholder="搜索本页" v-model="filter">
            <button class="btn" :disabled="busy" @click="load">刷新</button>
          </div>
          <button v-for="r in matches" :key="String(r[page.key])" class="record" :disabled="busy" @click="open(r)">
            <strong>{{r[page.label]}}</strong><small class="muted">{{r[page.subtitle]}}</small>
          </button>
          <p v-if="!busy&&!matches.length&&!issue" class="muted">{{filter?'没有匹配的记录':'暂无内容'}}</p>
          <div class="row">
            <button class="btn btn--sm" :disabled="busy||number===1" @click="run(s=>list(s,number-1))">上一页</button>
            <span>{{number}} / {{Math.max(1,Math.ceil(total/page.pageSize))}}</span>
            <button class="btn btn--sm" :disabled="busy||number*page.pageSize>=total" @click="run(s=>list(s,number+1))">下一页</button>
          </div>
        </section>
        <ExtensionArguments v-else-if="page.type==='form'" :key="pageId" :schema="m.tools.find(t=>t.name===page.tool)?.inputSchema" :label="page.title" :busy="busy" @run="submit"/>
        <PluginFiles v-show="!previews.length" v-if="page.type==='files'" :key="pageId" :id="id" :revision="state.revision" :page="page" :page-id="pageId" :parse="state.documents&&m.permissions.includes('files.parse')" @preview="items=>{from=pageId;previews=items}"/>
      </template>
    </template>
    <button v-else-if="!busy" class="btn" @click="load">重新加载</button>
  </section>
</template>
<style scoped>
.plugin-page{padding:clamp(14px,3vw,28px);font-size:14px;overflow-wrap:anywhere;line-height:1.65}
.stack,.plugin-page :deep(.stack){display:grid;gap:16px;grid-template-columns:minmax(0,1fr)}
.plugin-page :deep(.row){display:flex;gap:10px;align-items:center;flex-wrap:wrap}
.plugin-page :deep(.grow){flex:1 1 180px;min-width:0}
.plugin-page :deep(.field){max-width:100%}
header{border-bottom:1px solid var(--paper-line);padding-bottom:14px}
h2{font-size:19px}h3{font-size:16px}.connect{max-width:550px;width:100%;margin:14px auto}
.connect label{display:grid;gap:5px}.plain{white-space:pre-wrap}.body{line-height:1.9;max-height:58vh;overflow:auto}
.record{display:grid;gap:4px;background:transparent;color:inherit;cursor:pointer;text-align:left;border:0;border-bottom:1px solid var(--paper-line);padding:10px}
.record:hover,.issue{background:var(--paper-muted);border-radius:var(--r-md)}.issue{padding:12px}
</style>
