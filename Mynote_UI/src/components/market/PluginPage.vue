<script setup lang="ts">
import {computed,inject,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import type {Release} from '@/api/extensions'
import {getCode} from '@/api/http'
import {platform,disclosure,type Status,type Draft} from '@/api/platform'
import ExtensionArguments from '@/components/notes/ExtensionArguments.vue'
import PluginFiles from './PluginFiles.vue'
import PluginSave from './PluginSave.vue'
import {mailUpdates} from './mailUpdates'
const props=defineProps<{release:Release;pages:string[];floating?:boolean;manage?:boolean|number;editor?:boolean;pick?:{consumer:string;step:string;message:string}}>()
const emit=defineEmits<{close:[];insert:[text:string];picked:[ticket:string];arrival:[];newMail:[hasNew:boolean];reconnect:[needed:boolean]}>()
const m=props.release.manifest
const autoExpand=defineModel<boolean>('autoExpand')
const plan=m.platform!
const id=props.release.id
const pageId=ref(props.pages[0]!)
const page=computed(()=>plan.pages[pageId.value]!)
const binding=computed(()=>plan.tools.find(t=>t.id===page.value.tool)?.connection)
const service=computed(()=>binding.value?plan.services[binding.value]:undefined)
const qq=computed(()=>service.value?.id==='qq-mail-reader')
const state=ref<Status>()
const accounts=computed(()=>binding.value?state.value?.connections[binding.value]:undefined)
const active=computed(()=>accounts.value?.current)
const current=computed(()=>accounts.value?.accounts.find(a=>a.id===active.value))
const saved=computed(()=>binding.value?state.value?.remembered?.[binding.value]:undefined)
const remember=ref(true)
const resuming=ref(false)
let retryDelay=30000
const managing=ref(!!props.manage),login=ref(false),address=ref(''),secret=ref(''),issue=ref(''),busy=ref(false)
const previews=ref<Draft[]>([]),from=ref(''),detail=ref<Draft>()
type Row=Record<string,string|number|boolean>
const rows=ref<Row[]>([]),total=ref(0),number=ref(1),filter=ref('')
const matches=computed(()=>rows.value.filter(r=>[r[page.value.label],r[page.value.subtitle]].join(' ').toLowerCase().includes(filter.value.toLowerCase())))
const launch=inject<((nonce:string)=>Promise<void>)|null>('plugin-launch',null)
const inbox=computed(()=>props.floating&&qq.value&&page.value.type==='list'&&page.value.tool==='list')
const newIds=ref(new Set<number>())
const delayed=ref(false)
let latest:number|undefined, polling:AbortController|undefined
watch(()=>newIds.value.size,n=>emit('newMail',n>0))
function observeMail(messages:Row[]){
  const update=mailUpdates(latest,messages)
  latest=update.latest
  delayed.value=false
  if(update.arrivals.length){
    for(const id of update.arrivals)newIds.value.add(id)
    emit('arrival')
  }
}
async function checkMail(){
  if(busy.value||polling||!active.value||!inbox.value)return
  const op=polling=new AbortController()
  try{
    const data=await call('list',{page:1},op.signal)
    const messages=data.messages as Row[]
    observeMail(messages)
    if(number.value===1){
      rows.value=messages
      total.value=Number(data.total)
    }
  }catch(e){
    if(op.signal.aborted)return
    if(getCode(e)===404)expired()
    else delayed.value=true
  }finally{if(polling===op)polling=undefined}
}
watch([()=>current.value?.savedId||active.value,inbox,pageId,()=>state.value?.revision],(_,__,cleanup)=>{
  latest=undefined
  newIds.value.clear()
  delayed.value=false
  if(!inbox.value||!active.value)return
  const interval=window.setInterval(checkMail,30000)
  cleanup(()=>{clearInterval(interval);polling?.abort();polling=undefined})
},{flush:'sync'})
watch(()=>props.pages,pages=>{if(!pages.includes(pageId.value))pageId.value=pages[0]!},{flush:'sync'})
let task:AbortController|undefined,timer:number|undefined
function cancel(){
  polling?.abort()
  task?.abort()
  task=undefined
  resuming.value=false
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
  const savedId=current.value?.savedId
  if(savedId&&savedId===saved.value?.id&&!saved.value.invalid&&!login.value&&!resuming.value){
    renew(savedId)
    return
  }
  showLogin('连接已失效，请重新连接后继续。')
}
function showLogin(message:string){
  emit('reconnect',true)
  clearTimeout(timer)
  cancel()
  clear()
  login.value=true
  if(accounts.value)accounts.value.current=undefined
  issue.value=message
}
function renew(savedId:string){
  void run(signal=>refresh(signal,savedId))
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
    if(service.value&&getCode(e)===404&&!resuming.value)expired()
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
  if(inbox.value&&n===1)observeMail(rows.value)
  total.value=Number(data.total??rows.value.length)
  number.value=n
  filter.value=''
  detail.value=undefined
}
async function refresh(signal:AbortSignal,renewId?:string,allowResume=true){
  let next:Status
  try {
    next=await platform.status(id)
    signal.throwIfAborted()
    const key=binding.value
    const remembered=key?next.remembered?.[key]:undefined
    const group=key?next.connections[key]:undefined
    const connected=group?.current
    if(renewId&&(!remembered||renewId!==remembered.id||remembered.invalid||
      (connected&&group.accounts.find(a=>a.id===connected)?.savedId!==renewId))){
      state.value=next
      showLogin('已保存的账号已变化，请重新连接。')
      return
    }
    if(key&&remembered?.id&&!remembered.invalid&&!connected&&allowResume&&(!managing.value||renewId)){
      if(!state.value)state.value=next
      renewId=remembered.id
      resuming.value=true
      await platform.run(id,'connection',{action:'resume',binding:key,revision:next.revision,id:renewId},signal)
      signal.throwIfAborted()
      next=await platform.status(id)
      signal.throwIfAborted()
      const connectedAccount=next.connections[key]
      if(connectedAccount?.accounts.find(a=>a.id===connectedAccount.current)?.savedId!==renewId){
        state.value=next
        showLogin('连接已变化，请刷新后继续。')
        return
      }
    }
  } catch(e) {
    if(signal.aborted)return
    if(!renewId)throw e
    const rejected=getCode(e)===1001
    if(rejected&&saved.value)saved.value.invalid=true
    showLogin(rejected?'邮箱拒绝了已保存的授权码，请检查 IMAP 服务并重新授权。':(e as Error).message)
    if(!rejected&&getCode(e)!==404&&getCode(e)!==403){
      const key=renewId
      timer=window.setTimeout(()=>{if(!managing.value&&!address.value&&!secret.value&&!busy.value)renew(key)},retryDelay)
      retryDelay=Math.min(120000,retryDelay*2)
    }
    return
  } finally {if(!signal.aborted||task?.signal===signal)resuming.value=false}
  signal.throwIfAborted()
  const continued=!!renewId&&renewId===current.value?.savedId&&state.value?.revision===next.revision
  if(!continued&&state.value&&(state.value.revision!==next.revision||binding.value&&active.value!==next.connections[binding.value]?.current)){
    clear()
    number.value=1
  }
  state.value=next
  clearTimeout(timer)
  retryDelay=30000
  if(current.value) timer=window.setTimeout(expired,Math.max(1000,current.value.expires-(next.serverTime??Date.now())+500))
  login.value=!!service.value&&!active.value
  emit('reconnect',login.value&&!!saved.value?.invalid)
  if(continued){
    if(inbox.value)window.setTimeout(()=>{if(!signal.aborted)void checkMail()},0)
  }else if(!login.value&&!managing.value&&page.value.type==='list')await list(signal,number.value)
}
function load(){return run(refresh)}
onMounted(load)
watch(()=>props.manage,value=>{managing.value=!!value;clear();void load()})
watch(pageId,()=>{clear();number.value=1;managing.value=false;void load()})
function connection(action:string,key?:string){
  if(action==='forget'&&!confirm('从服务器删除已保存的账号和授权信息，并断开各设备通过此绑定建立的连接？'))return
  const save=action==='connect'&&!!saved.value&&remember.value
  const account=qq.value&&/^\d+$/.test(address.value)?address.value+'@qq.com':address.value
  const code=qq.value?secret.value.trim():secret.value
  const popup=!launch&&['authorize','settings'].includes(action)?window.open('about:blank','_blank'):null
  if(popup)popup.opener=null
  void run(async signal=>{
    const send=(action:string,idValue?:string)=>platform.run<string|boolean>(id,'connection',{
      action,binding:binding.value,revision:state.value!.revision,id:idValue,
      ...(action==='connect'?{account,secret:code}:{}),
      ...(save?{remember:true,id:saved.value?.id}:{})
    },signal)
    if(['switch','disconnect','forget'].includes(action)){clear();number.value=1}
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
    managing.value=action==='disconnect'||action==='forget'
    await refresh(signal,undefined,false)
  })
}
function open(row:Row){
  const config=plan.pages[page.value.detail]!
  void run(async signal=>{
    const key=row[page.value.key]!
    const data=await call(config.tool,{[config.argument]:key},signal)
    if(inbox.value)newIds.value.delete(Number(row.uid))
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
  <section class="plugin-page stack" :class="{card:!floating,floating}">
    <header v-if="!floating||state" class="row">
      <button v-if="!floating" class="btn btn--sm" @click="emit('close')">‹ {{pick?'取消工作流':editor?'返回插件':'已安装'}}</button>
      <h2 v-if="!floating" class="grow">{{m.name}}</h2>
      <small v-else class="grow muted">{{release.authorName}} · v{{m.version}}</small>
      <span v-if="current" class="chip">{{current.label}}</span>
      <button v-if="state" class="btn btn--sm" :disabled="busy" @click="managing=!managing;clear();load()">{{managing?'返回使用':'账号与权限'}}</button>
    </header>
    <nav v-if="pages.length>1" class="row">
      <button v-for="p in pages" :key="p" class="btn btn--sm" :class="{'btn--primary':p===pageId}" @click="pageId=p">{{plan.pages[p]?.title}}</button>
    </nav>
    <div v-if="inbox&&active" class="mail-status row">
      <small class="grow">{{delayed?'检查新邮件失败，稍后自动重试':'每 30 秒检查新邮件 · 收起后仍提醒'}}</small>
      <label><input type="checkbox" v-model="autoExpand"> 新邮件自动展开</label>
      <button v-if="newIds.size" class="btn btn--sm" @click="newIds.clear()">清除新邮件标记</button>
    </div>
    <p v-if="busy" role="status">{{resuming?'正在自动连接…':'正在处理…'}} <button v-if="!resuming" class="btn btn--sm" @click="cancel">取消等待</button></p>
    <p v-if="issue" class="issue" role="alert">{{issue}} <button class="btn btn--sm" @click="load">重试</button></p>
    <template v-if="state">
      <section class="stack" v-if="managing">
        <h3>安装授权 · v{{m.version}}</h3>
        <p class="muted">{{release.authorName}} · {{state.grantedAt}}</p>
        <p class="plain">{{disclosure(m)}}</p>
        <div v-for="a in accounts?.accounts" class="row" :key="a.id">
          <strong>{{a.label}}</strong><small>{{a.id===active?'使用中':'已连接'}}</small>
          <button v-if="a.id!==active" class="btn btn--sm" :disabled="busy" @click="connection('switch',a.id)">切换账号</button>
          <button v-if="!a.savedId" class="btn btn--sm" :disabled="busy" @click="connection('disconnect',a.id)">断开连接</button>
        </div>
        <button v-if="service&&!login" class="btn" @click="remember=!saved?.id;login=true">连接其他账号</button>
      </section>
      <section v-if="saved?.id&&(managing||login)" class="row guide">
        <span class="grow">{{saved.label}} · {{saved.invalid?'需重新授权':'已记住'}}</span>
        <button v-if="!active&&!saved.invalid" class="btn btn--sm" :disabled="busy" @click="managing=false;load()">使用已保存账号</button>
        <button class="btn btn--sm" :disabled="busy" @click="connection('forget',saved.id)">断开并忘记账号</button>
      </section>
      <form v-if="login&&service" class="stack connect" autocomplete="off" @submit.prevent="connection(service.auth==='oauth'?'authorize':'connect')">
        <h3>{{qq?'连接 QQ 邮箱':'连接账号'}}</h3>
        <template v-if="qq">
          <div class="guide stack">
            <strong>在 QQ 邮箱官网获取授权码</strong>
            <p>登录后进入「设置 → 账号与安全 → 安全设置」，开启 IMAP 服务，生成并复制 16 位授权码。</p>
            <button v-if="service.settings" type="button" class="btn" :disabled="busy" @click="connection('settings')">打开 QQ 邮箱官网 ↗</button>
          </div>
          <label>QQ 号或 QQ 邮箱地址<input v-model.trim="address" class="field" required maxlength="71" placeholder="QQ 号或 xxx@qq.com" autocomplete="off"></label>
          <label>邮箱授权码<input v-model.trim="secret" class="field" required pattern="[A-Za-z0-9]{16}" title="请输入 16 位邮箱授权码" type="password" placeholder="16 位授权码，请勿填写 QQ 密码" autocomplete="new-password"></label>
          <small>{{service.operator}} · {{service.destination}}<br>授权码不会交给插件作者或 AI，不会自动保存邮件。</small>
          <details><summary>查看插件权限</summary><p class="plain">{{disclosure(m)}}</p></details>
        </template>
        <template v-else>
          <p>{{service.operator}} · {{service.destination}}</p>
          <p class="muted">{{service.hint}} {{service.retention}}</p>
          <p class="plain">{{disclosure(m)}}</p>
        </template>
        <template v-if="!qq&&service.auth==='secretForm'">
          <label>账号或邮箱<input v-model.trim="address" class="field" required maxlength="254" autocomplete="off"></label>
          <label>授权码或 API 密钥<input v-model="secret" class="field" required maxlength="4096" type="password" autocomplete="new-password"></label>
          <small>仅交给以上服务验证，不交给插件脚本或模型。</small>
        </template>
        <div v-if="saved" class="remember">
          <label><input type="checkbox" v-model="remember">记住账号，跨设备自动连接</label>
          <small v-if="remember">验证成功后，网站会加密保存账号和授权信息。{{saved.id?'新绑定将替换已保存的账号。':''}}可在「账号与权限」中删除。</small>
          <small v-else>仅连接约 10 分钟，不保存本次输入的授权信息。</small>
        </div>
        <div class="row">
          <button type="submit" class="btn btn--primary" :disabled="busy">{{service.auth==='oauth'?'登录并授权':'验证并连接'}}</button>
          <button v-if="!qq&&service.settings" type="button" class="btn" :disabled="busy" @click="connection('settings')">前往{{m.name}}设置 ↗</button>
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
            <strong><span v-if="inbox&&newIds.has(Number(r.uid))" class="fresh">新邮件</span>{{r[page.label]}}</strong>
            <small class="muted">{{r[page.subtitle]}}</small>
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
.plugin-page.floating{padding:16px}
.guide,.mail-status{padding:12px;background:var(--brand-soft);border-radius:var(--r-md);color:var(--brand-text)}
.fresh{display:inline-block;padding:1px 6px;border-radius:var(--r-sm);background:var(--brand-deep);color:white;font-size:12px;margin-right:6px}
.connect summary{cursor:pointer;color:var(--brand-text)}
.connect .remember label{display:flex;align-items:center;gap:8px}
.remember small{color:var(--ink-2)}
.floating .body{max-height:none}
.floating .connect{margin:0 auto}
.floating .record{font-size:14px;overflow-wrap:anywhere}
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
