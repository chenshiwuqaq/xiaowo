<script setup lang="ts">
import PluginPage from './PluginPage.vue'
import {usePluginWindows} from './pluginWindows'
import {platform,pluginLink} from '@/api/platform'
import {useRoute,useRouter} from 'vue-router'
import {watch} from 'vue'
import AppSelect from '@/components/common/AppSelect.vue'
import { ref,onMounted,computed } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { aiToolApi } from '@/api'
import { extensionApi, type Release, type Connection } from '@/api/extensions'
import { host, impact, checkImpact, type Grant, type Tool, type Bindings, type Variable } from '@/api/composition'
import type { AiToolDetail } from '@/api/types'
import AiPluginEditorDialog from './AiPluginEditorDialog.vue'
import PluginDetailDialog from './PluginDetailDialog.vue'
import ExtensionDetailDialog from './ExtensionDetailDialog.vue'
import {kindOfAiPlugin} from './pluginKinds'
import {groupReleases} from './extensionGroups'
defineProps<{mode:'connections'|'installed'}>()
const releases=ref<Release[]>([]), connections=ref<Connection[]>([]), mine=ref<AiToolDetail[]>([])
const bindings=ref<Record<string,Bindings>>({})
function sources(t:Tool,type:string){
  return tools.value.filter(s=>s.enabled&&s.connected&&s.target.pluginId!==t.target.pluginId)
    .flatMap(s=>s.outputs.filter(f=>f.type===type).map(f=>({author:s.author,ref:{target:s.target,outputKey:f.key,label:f.label,type}})))
}
function key(v?:Variable){return v?[v.target.pluginId,v.target.toolKey,v.outputKey].join(':'):''}
function select(t:Tool,k:string,type:string,value:string) {
  const v=sources(t,type).find(s=>key(s.ref)===value)
  const map=bindings.value[t.runtime]!.variables
  if(v)map[k]=v.ref
  else delete map[k]
}
function saveBinding(t:Tool){return act(()=>host.bind(bindings.value[t.runtime]!),'已保存，首次读取时需授权')}
const grants=ref<Grant[]>([]), tools=ref<Tool[]>([]), busy=ref(false)
const name=ref(''),endpoint=ref(''),query=ref('')
const detail=ref<number|null>(null), ext=ref<Release|null>(null), fork=ref<AiToolDetail|null>(null)
const installed=computed(()=>groupReleases(releases.value.filter(r=>r.published||r.installed||r.mine),{},{installedOnly:true}))
const route=useRoute(),router=useRouter()
const windows=usePluginWindows()
const labels=ref<Record<number,string>>({})
const pages=(r:Release)=>r.manifest.platform?.entries.filter(e=>e.surface==='library').map(e=>e.page)??[]
const current=computed(()=>releases.value.find(r=>r.installed&&r.enabled&&r.id===Number(route.query.plugin)&&pages(r).length))
async function updateLabels(){
  if(windows)return
  for(const r of releases.value.filter(r=>r.installed&&r.enabled&&pages(r).length)){
    const plan=r.manifest.platform!
    try{
      const status=await platform.status(r.id)
      const page=plan.pages[pages(r)[0]!]!
      const binding=plan.tools.find(t=>t.id===page.tool)?.connection
      const needs=binding&&!status.connections[binding]?.current
      labels.value[r.id]=needs?(status.connections[binding!]?.accounts.length?'重新连接':'连接账号'):'打开'
    }catch{labels.value[r.id]='重试'}
  }
}
watch(()=>route.query.plugin,id=>{if(!id)void updateLabels()})
function close(){void router.replace({path:'/market',query:{panel:'installed'}})}
const matches=(s:string)=>s.toLowerCase().includes(query.value.trim().toLowerCase())
async function refresh(){
  try{
    const [rs,cs,ts,gs,ls,bs]=await Promise.all([extensionApi.list(),extensionApi.connections(),host.catalog(),host.grants(),aiToolApi.mine(),host.bindings()])
    bindings.value=Object.fromEntries(bs.map(b=>[b.runtime,b]))
    windows?.reconcile(rs)
    releases.value=rs;if(!route.query.plugin)void updateLabels();connections.value=cs;tools.value=ts;grants.value=gs;mine.value=ls
  }catch(e){ElMessage.error((e as Error).message)}
}
onMounted(refresh)
async function act(fn:()=>Promise<unknown>,message='已更新'){
  if(busy.value)return
  busy.value=true
  try{await fn();await refresh();ElMessage.success(message)}
  catch(e){ElMessage.error((e as Error).message)}
  finally{busy.value=false}
}
function find(id:string,key?:string){return tools.value.find(t=>t.target.pluginId===id&&(!key||t.target.toolKey===key))}
function viewVersion(versions:Release[],value:string|number){
  ext.value=versions.find(r=>r.id===Number(value))??null
}
async function change(t:AiToolDetail|Release,remove=false){
  const msg=await impact(t.pluginId)
  if((msg||remove)&&!await ElMessageBox.confirm((remove?'卸载后将清除已保存的插件结果和独立存储。':'')+msg,'依赖检查',{confirmButtonText:'继续',cancelButtonText:'取消'}).then(()=>true,()=>false))return
  await act(async()=>{
    if('manifest' in t){
      await (remove?extensionApi.uninstall(t.id):extensionApi.enable(t.id,!t.enabled))
      if(remove||t.enabled)windows?.close(t.id,false)
      return
    }
    return remove?aiToolApi.remove(t.id!):aiToolApi.toggle(t.id!)
  })
}
function testConnection(c:Connection){return act(()=>extensionApi.discover(c.endpoint),'连接正常')}
function reconnect(r:Release){return act(()=>extensionApi.bind(r.id,r.connectionId!))}
function removeGrant(g:Grant){return act(()=>host.grant(g,false),'已撤销授权')}
async function bind(r:Release,value:string|number){
  const id=Number(value)||null
  if(!await checkImpact(r.pluginId))return
  await act(()=>extensionApi.bind(r.id,id))
}
async function revoke(c:Connection){
  const affected=releases.value.filter(r=>r.connectionId===c.id).map(r=>r.manifest.name)
  if(await ElMessageBox.confirm('撤销后需要重新连接。'+affected.join('、'),c.name,{confirmButtonText:'撤销',cancelButtonText:'取消'}).then(()=>true,()=>false))
    await act(()=>extensionApi.revoke(c.id))
}
async function connect(){
  await act(async()=>{await extensionApi.connect(name.value,endpoint.value);name.value='';endpoint.value=''},'服务验证通过，已保存个人连接')
}
</script>
<template>
<section class="library">
  <template v-if="mode==='connections'">
    <form class="card block" @submit.prevent="connect">
      <h2>个人 MCP 连接</h2>
      <p class="muted">请使用部署端允许的服务地址。连接仅自己可见，检查连接时只请求工具清单。不要在地址中填写密钥。</p>
      <div class="line">
        <input v-model.trim="name" class="field" required maxlength="100" placeholder="连接名称">
        <input v-model.trim="endpoint" class="field grow" type="url" required placeholder="https://example.com/mcp">
        <button class="btn btn--primary" :disabled="busy">连接并保存</button>
      </div>
    </form>
    <article v-for="c in connections" :key="c.id" class="card line">
      <div class="grow"><strong>{{c.name}}</strong><p class="muted">{{c.endpoint}}</p></div>
      <button class="btn btn--sm" @click="testConnection(c)">检查连接</button>
      <button class="btn btn--sm" @click="revoke(c)">撤销</button>
    </article>
    <h2>绑定已安装工具</h2>
    <p v-if="!releases.some(r=>r.installed&&r.manifest.runtime==='mcp')" class="muted">安装 MCP 工具后，在这里选择个人连接。</p>
    <article v-for="r in releases.filter(r=>r.installed&&r.manifest.runtime==='mcp')" :key="r.id" class="card line">
      <strong class="grow">{{r.manifest.name}} · {{r.authorName}}</strong>
      <AppSelect class="connection-select" :model-value="r.connectionId ?? ''" :disabled="busy"
        :aria-label="r.manifest.name + ' 的个人连接'"
        :options="[{ value: '', label: '未绑定' }, ...connections.map(c => ({ value: c.id, label: c.name, hint: c.endpoint }))]"
        @update:model-value="bind(r, $event)" />
      <button v-if="r.connectionId" class="btn btn--sm" @click="reconnect(r)">重新连接</button>
    </article>
  </template>
  <PluginPage v-else-if="current" :key="current.id" :release="current" :pages="pages(current)" :manage="route.query.manage==='1'" @close="close"/>
  <template v-else>
    <div class="line"><h2 class="grow">已安装</h2><input v-model="query" class="field" placeholder="搜索已安装插件"></div>
    <p class="muted">在「个人设置 → 笔记类型」为笔记类型勾选提示词和快捷工作流。更新时会再次核对权限。</p>
    <article v-for="t in mine.filter(t=>t.marketId&&matches(t.name))" :key="t.id" class="line card">
      <div class="grow"><strong>{{t.name}}</strong><p class="muted">{{find(t.pluginId!)?.author}} · {{t.enabled?'已启用':'已停用'}}</p></div>
      <button class="btn btn--sm" @click="detail=t.marketId!">详情与更新</button>
      <button class="btn btn--sm" @click="fork=t">另存为</button>
      <button class="btn btn--sm" @click="change(t)">{{t.enabled?'停用':'启用'}}</button>
      <button class="btn btn--sm" @click="change(t,true)">卸载</button>
    </article>
    <article v-for="g in installed.filter(g=>matches(g.current!.manifest.name))" :key="g.key" class="card line">
      <div class="grow"><strong>{{g.current!.manifest.name}}</strong><p class="muted">{{g.current!.authorName}} · v{{g.current!.manifest.version}} · {{g.current!.enabled?'已启用':'已停用'}}</p></div>
      <button v-if="windows&&g.current!.enabled&&pages(g.current!).length" class="btn btn--primary" @click="windows.open(g.current!)">{{windows.find(g.current!.id)?'显示浮窗':'打开浮窗'}}</button>
      <RouterLink v-else-if="g.current!.enabled&&pages(g.current!).length" class="btn btn--primary" :to="pluginLink(g.current!.id)">{{labels[g.current!.id]||'打开'}}</RouterLink>
      <RouterLink v-else-if="g.current!.enabled" class="btn btn--primary" :to="{path:'/notes',query:{extension:g.current!.id}}">在笔记中打开</RouterLink>
      <button v-else class="btn btn--primary" @click="change(g.current!)">启用</button>
      <details class="management"><summary>管理</summary><div class="line">
      <button v-if="windows&&g.current!.enabled&&pages(g.current!).length" class="btn btn--sm" @click="windows.open(g.current!,undefined,true)">账号与权限</button>
      <RouterLink v-else-if="g.current!.enabled&&pages(g.current!).length" class="btn btn--sm" :to="pluginLink(g.current!.id,true)">账号与权限</RouterLink>
      <AppSelect :model-value="g.current!.id" aria-label="查看其他版本"
        :options="g.versions.map(r => ({ value: r.id, label: 'v' + r.manifest.version }))"
        @update:model-value="viewVersion(g.versions, $event)" />
      <button class="btn btn--sm" @click="ext=g.release">{{g.release.id!==g.current!.id?'查看更新':'详情'}}</button>
      <button class="btn btn--sm" @click="change(g.current!)">{{g.current!.enabled?'停用':'启用'}}</button>
      <button class="btn btn--sm" @click="change(g.current!,true)">卸载</button>
      </div></details>
      <details v-for="t in tools.filter(t=>t.target.pluginId===g.current!.pluginId&&t.inputs.length&&t.enabled&&t.connected)" :key="t.runtime" style="width:100%">
        <summary>绑定工具输入 · {{t.target.toolKey}}</summary>
        <div class="block">
          <label v-for="f in t.inputs" :key="f.key">{{f.label}}
            <AppSelect :model-value="key(bindings[t.runtime]?.variables[f.key])" :aria-label="f.label"
              :options="[{ value: '', label: '运行时填写' }, ...sources(t,f.type).map(v => ({
                value: key(v.ref), label: v.ref.target.name + ' · ' + v.ref.label, hint: v.author
              }))]" @update:model-value="select(t,f.key,f.type,String($event))" />
          </label>
          <input v-if="t.outputs.length" v-model="bindings[t.runtime]!.purpose" class="field" placeholder="请说明再次开放的来源及用途">
          <button class="btn btn--sm" @click="saveBinding(t)">保存个人绑定</button>
        </div>
      </details>
    </article>
    <p v-if="!mine.some(t=>t.marketId)&&!installed.length" class="card muted">还没有安装插件，去「发现插件」选一个试试。</p>
    <h2>变量授权</h2>
    <p v-if="!grants.length" class="muted">尚未授权任何插件读取其他插件的字段。</p>
    <article v-for="g in grants" :key="g.policy+g.field+g.source" class="line card">
      <div class="grow">{{find(g.consumer)?.target.name}} 读取 {{find(g.source,g.tool)?.target.name}} · {{find(g.source,g.tool)?.outputs.find(f=>f.key===g.field)?.label||g.field}}</div>
      <button class="btn btn--sm" @click="removeGrant(g)">撤销授权</button>
    </article>
    <PluginDetailDialog :plugin-id="detail" @changed="refresh" @close="detail=null"/>
    <ExtensionDetailDialog :release="ext" :interactive="!!ext?.published" @changed="refresh" @close="ext=null"/>
    <AiPluginEditorDialog v-if="fork" open :kind="kindOfAiPlugin(fork.systemPrompt)" :editing="fork" @saved="fork=null;refresh()" @close="fork=null"/>
  </template>
</section>
</template>
<style scoped>
.management[open]{width:100%}.management summary{padding-inline:8px}.connection-select{flex:1 1 230px}
.library,.block{display:grid;gap:14px;grid-template-columns:minmax(0,1fr);font-size:13px}
h2{font-size:16px}.line{display:flex;align-items:center;gap:9px;flex-wrap:wrap}
.card{padding:var(--sp-4)}.grow{flex:1 1 210px;min-width:0;overflow-wrap:anywhere}.field{width:auto;max-width:100%}
p{line-height:1.7}summary{cursor:pointer;color:var(--brand-text);padding-block:6px}
</style>
