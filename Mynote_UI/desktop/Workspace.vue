<script setup lang="ts">
import {
  Collection,
  Plus,
  Search,
  Delete,
  Refresh,
  Setting,
  Upload,
  Download,
  Notebook,
  ArrowLeft,
  ArrowRight,
  Connection,
  EditPen,
  Warning,
} from '@element-plus/icons-vue'
import { EDITOR_FONTS, editorFont } from '../src/utils/editorFonts'
import {computed,watch,defineAsyncComponent,onMounted,onUnmounted,ref} from 'vue'
import {bindAccount,account} from './bridge'
import Guide from './Guide.vue'
const Diagrams=defineAsyncComponent(()=>import('./Diagrams.vue'))
import Account from './Account.vue'
const Models=defineAsyncComponent(()=>import('../src/components/settings/AiModelSection.vue'))
const Market=defineAsyncComponent(()=>import('../src/views/MarketView.vue'))
import { kinds, noteLabel, serviceLabel } from './syncState'
import Home from './Home.vue'
import Catalog from './Catalog.vue'
import { diffLines } from 'diff'
import { aiApi } from '../src/api'
import type { Anchor } from './review'
const Online=defineAsyncComponent(()=>import('./Online.vue'))
import {openRegistration} from './repository'
import SignIn from './SignIn.vue'
import type {Folder} from './repository'
import Editor from './Editor.vue'
import { useWorkspace } from './useWorkspace'
const {
  accepted, applyResult, dirty, homeNote, equip, catalogEdit, historyAction, historyPreview,
  multi, selected, results, action, batchFolder, selectRow, selectPage, clearSelection, prepareBatch, runBatch,
  composingMeta, kind, inventory, requestUpload, confirmUpload, missingImages, loadImages, settle,
  closePanel,
  cloud, syncing, networkError, history, verify, onlineAction,
  archives,
  draftChanged,
  readBackup,
  repo,
  status,
  note,
  editor,
  key,
  list,
  offset,
  more,
  term,
  scope,
  folder,
  tag,
  busy,
  loaded,
  error,
  notice,
  panel,
  imports,
  destination,
  category,
  remote,
  conflicts,
  choices,
  preview,
  backups,
  tags,
  locked,
  state,
  edit,
  flush,
  report,
  login,
  logout,
  sync,
  toggle,
  open,
  create,
  trash,
  pick,
  importDocs,
  exportDocs,
  simulate,
  submitRemote,
  review,
  choose,
  resolve,
  preference,
  utility,
  restoreCopy,
  page,
} = useWorkspace()
watch(repo,(r)=>{bindAccount(r);if(!r)document.documentElement.style.removeProperty('--brand-base')},{flush:'sync'})
watch(()=>status.value?.prefs.brand,(v)=>{
  if(v && /^#[0-9a-f]{6}$/i.test(v)) document.documentElement.style.setProperty('--brand-base',v)
  else document.documentElement.style.removeProperty('--brand-base')
})
const activeCloud=computed(()=>cloud.value && !!status.value?.online && !status.value.expired)
const extension=ref<number>()
function workspaceLink(event:Event){
 const url=new URL((event as CustomEvent<string>).detail)
 if(panel.value==='tools'&&url.pathname==='/settings')panel.value='typePlugins'
 else if(panel.value==='tools'&&url.pathname==='/market')panel.value='plugins'
 else if(panel.value==='plugins'&&url.pathname==='/notes'){
   if(!note.value?.serverId || !clean.value){ report('请先选择一篇已同步的笔记');return }
   panel.value=''
   void tools('plugins','',Number(url.searchParams.get('extension'))||undefined)
 }
}
onMounted(()=>window.addEventListener('workspace-link',workspaceLink))
onUnmounted(()=>window.removeEventListener('workspace-link',workspaceLink))
const replay=ref(false)
const configured=ref(false),anchor=ref<Anchor>(),quick=ref(''),instruction=ref('')
watch([repo,activeCloud],async ([r,online])=>{
 configured.value=false
 anchor.value=undefined
 quick.value=instruction.value=''
 if(r && r.account!==3){
   try{
    const step=await r.call<number>('deskCache',{name:'guide'})
    if(step>0 && r===repo.value && !panel.value){ replay.value=false;panel.value='guide' }
   }catch(e){if(r===repo.value)report(e)}
   return
 }
 if(!r||!online)return
 try{
   const p=await account.fetchProfile()
   if(r!==repo.value||!activeCloud.value)return
   if(p.guideStep>0 && !panel.value){replay.value=false;panel.value='guide'}
   const ai=await aiApi.status()
   if(r===repo.value)configured.value=ai.configured
 }catch{ /* Local editing does not depend on profile or model availability. */ }
})
async function tools(action='',prompt='',testId?:number){
 extension.value=testId
 try{
  const selected=editor.value?.capture()||{selection:''}
  const n=note.value
  await flush()
  if(n!==note.value||dirty.value||panel.value||!activeCloud.value)return
  quick.value=action;instruction.value=prompt
  anchor.value=n&&n.serverId&&!locked.value?{uid:n.uid,rev:n.rev,content:n.fields.content,...selected}:undefined
  panel.value='tools'
 }catch(e){report(e)}
}
const searchBox=ref<HTMLInputElement>()
function keys(event:KeyboardEvent){
 if(event.isComposing||!repo.value||busy.value||document.querySelector('.el-overlay,dialog[open]'))return
 if(panel.value){
  if(event.key==='Escape')void closePanel()
  return
 }
 if(!event.ctrlKey||event.altKey||event.shiftKey)return
 const key=event.key.toLowerCase()
 if(!['f','n','arrowdown','arrowup'].includes(key))return
 event.preventDefault()
 if(key==='f'){searchBox.value?.focus();searchBox.value?.select()}
 else if(key==='n')void create()
 else {
  const i=list.value.findIndex(n=>n.id===note.value?.id)
  const row=list.value[i+(key==='arrowdown'?1:-1)]
  if(row)void open(row.id)
 }
}
onMounted(()=>window.addEventListener('keydown',keys,true))
onUnmounted(()=>window.removeEventListener('keydown',keys,true))
function flatten(nodes: Folder[], prefix=''): {id:string;name:string}[] {
 return nodes.flatMap(f=>[{id:String(f.id),name:prefix+f.name},...flatten(f.children??[],prefix+f.name+' / ')])
}
const folders = computed(()=>[{id:'0',name:'未分类'},...(!cloud.value?[{id:'1',name:'研究手记'},{id:'2',name:'生活片段'}]:flatten(status.value?.catalog?.folders??[]))])
const types = computed(()=>status.value?.catalog?.types?.items??['科研','生活','小说','随笔'].map((name,i)=>({id:i+1,name})))
const historyDiff=computed(()=>historyPreview.value && note.value ?
  diffLines(note.value.fields.content,historyPreview.value.content,{timeout:150,maxEditLength:3000}) : undefined)
const clean=computed(()=>note.value && ['confirmed','downloaded'].includes(note.value.sync.kind))
const accounts = ['', '小禾', '小满']
const date = (v: number) =>
  new Date(v).toLocaleString('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  })
</script>
<template>
  <div class="toast" v-if="error || notice" :class="{ failure: error }">
    {{ error || notice }}
    <button v-if="error && note" @click="exportDocs('draft')">另存草稿</button>
    <button v-if="error && note" @click="flush().catch(report)">重试保存</button>
    <button @click="notice = error = ''">关闭</button>
  </div>
  <section v-if="!repo || !status" class="welcome">
    <div class="window" aria-hidden="true">
      <div class="sun"></div>
      <div class="hill"></div>
      <div class="hill front"></div>
    </div>
    <div class="intro">
      <span class="eyebrow">小窝笔记　/　WINDOWS 内测</span>
      <h1>给想法留个小窝</h1>
      <p>登录后可离线写作，笔记加密保存在此电脑。<br />兼容模式支持下载和另存副本，编辑保留在本机。</p>
      <template v-if="loaded">
        <SignIn :busy="busy" @submit="login(3,$event)" />
        <button class="signup" @click="openRegistration().catch(report)">在网页注册账号 ↗</button>
        <details class="demo"><summary>离线体验 · 与正式账号分开保存</summary>
          <button :disabled="busy" @click="login(1)">以小禾体验</button>
          <button :disabled="busy" @click="login(2)">以小满体验</button>
        </details>
      </template>
      <p v-else>正在打开本机工作区…</p>
    </div>
  </section>
  <main
    v-else
    :style="{ '--size': (status.prefs.size || 17) + 'px', '--face': editorFont(status.prefs.font).stack }"
  >
    <aside>
      <header>
        <span class="brand"><Notebook />小窝笔记</span
        ><button title="本机与同步" @click="panel = 'settings'"><Setting /></button>
      </header>
      <nav class="sections">
        <button @click="flush().then(()=>panel='home').catch(report)">首页</button>
        <button @click="scope='all';term=tag=folder=''">笔记</button>
        <button v-if="cloud" :disabled="!status.online||syncing||status.expired" @click="panel='plugins'">插件</button>
        <button @click="panel='settings'">设置</button>
      </nav>
      <button class="primary wide" @click="create"><Plus />新建笔记</button>
      <label class="search"
        ><Search /><input ref="searchBox" v-model="term" placeholder="搜索本机笔记" type="search"
      /></label>
      <nav>
        <button :class="{ active: scope === 'all' }" @click="scope = 'all'"><Collection />全部</button>
        <button :class="{ active: scope === 'pending' }" @click="scope = 'pending'">
          待同步 {{ status.pending }}
        </button>
        <button :class="{ active: scope === 'trash' }" @click="scope = 'trash'" title="回收站">
          <Delete />
        </button>
      </nav>
      <select v-if="scope==='pending'" class="queue-filter" v-model="kind" aria-label="待同步分类">
        <option value="">全部待同步与待核对</option>
        <option v-for="(label,code) in kinds" :key="code" v-show="!['confirmed','downloaded'].includes(code)" :value="code">{{ label }}</option>
      </select>
      <div class="filters">
        <select v-model="folder">
          <option value="">所有目录</option>
          <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
        </select>
        <input v-model="tag" list="tag-options" placeholder="# 筛选标签" />
        <datalist id="tag-options"><option v-for="t in status.catalog?.tags" :key="t.id" :value="t.name" /></datalist>
      </div>
      <button
        v-if="status.conflicts"
        class="warn wide"
        @click="
          scope = 'conflict';
          term = folder = tag = ''
        "
      >
        <Warning />有 {{ status.conflicts }} 篇需要处理
      </button>
      <div class="batch-bar">
        <button v-if="cloud&&!multi" :disabled="busy||syncing" @click="panel='catalog'">分类管理</button>
        <button @click="multi=!multi; clearSelection()">{{ multi ? '退出多选' : '批量整理' }}</button>
        <template v-if="multi">
          <button @click="selectPage">全选本页</button>
          <button @click="clearSelection">清空</button>
          <button v-if="cloud" :disabled="busy" @click="flush().then(()=>panel='diagrams').catch(report)">逻辑图</button>
          <small>已选 {{selected.length}} 篇 · 翻页或筛选即清空</small>
          <button v-if="scope!=='trash'" :disabled="!selected.length||busy" @click="prepareBatch('move')">移动</button>
          <button v-if="scope!=='trash'" :disabled="!selected.length||busy" @click="prepareBatch('trash')">回收</button>
          <button :disabled="!selected.length||busy" @click="exportDocs('selected')">导出 ZIP</button>
        </template>
      </div>
      <div class="list">
        <button
          v-for="item in list"
          :key="item.id"
          class="card"
          :class="{ chosen: multi ? selected.some(n=>n.uid===item.uid) : note?.id === item.id }"
          :aria-pressed="multi ? selected.some(n=>n.uid===item.uid) : undefined"
          @click="multi ? selectRow(item) : open(item.id)"
        >
          <strong><template v-if="multi">{{selected.some(n=>n.uid===item.uid)?'☑':'☐'}}　</template>{{ item.title || '未命名笔记' }}</strong>
          <span>{{ item.summary || '还没有正文' }}</span>
          <small
            >{{ date(item.modified) }} <b v-if="item.top">置顶</b>
            {{ noteLabel(item.sync,status,!!networkError) }}</small
          >
        </button>
        <p v-if="!list.length" class="muted">这里暂时没有笔记</p>
      </div>
      <nav v-if="offset || more">
        <button :disabled="!offset" @click="page(-1)"><ArrowLeft /></button>第 {{ offset / 50 + 1 }} 页<button
          :disabled="!more"
          @click="page(1)"
        >
          <ArrowRight />
        </button>
      </nav>
      <footer>
        <button @click="panel = 'settings'">{{cloud?status.name+' · HTTPS':accounts[repo.account]+' · 本机模拟'}}</button
        ><button
          @click="
            flush()
              .then(() => (panel = 'logout'))
              .catch(report)
          "
        >
          退出
        </button>
      </footer>
    </aside>
    <article>
      <header>
        <button :class="status.online ? 'connected' : 'paused'" @click="toggle">
          <Connection />{{ cloud ? !status.online?'已暂停':status.expired?'待验证':networkError?'连接中断':'云端连接' : status.online ? '模拟在线' : '模拟离线' }}
        </button>
        <button @click="sync(true)" :disabled="!status.online||syncing" title="立即核对全部笔记"><Refresh />{{ state }}</button>
        <div class="spacer"></div>
        <button v-if="cloud" :disabled="syncing||!status.online||status.expired" @mousedown.prevent @click="tools()">在线工具</button>
        <button @click="pick"><Upload />导入</button
        ><button @click="panel = 'export'"><Download />导出</button>
      </header>
      <div v-if="cloud" class="cloudbar">
        <template v-if="status.expired">登录已过期，本机可继续写作 <button @click="panel='reauth'">重新验证</button></template>
        <template v-else-if="networkError">{{ networkError }} <button @click="sync(true)">重试</button></template>
        <template v-else-if="syncing">正在核对笔记 · 已下载 {{status.downloaded}} / {{status.total}} 篇</template>
        <template v-else-if="!status.writable">{{ serviceLabel(status) }}
          <button v-if="status.protocol===0&&note&&!note.remote&&!note.fields.deleted" :disabled="!status.online" @click="panel='copy'">另存云端副本</button>
        </template>
        <template v-else>已下载 {{status.downloaded}} 篇 · 双向同步已开放</template>
      </div>
      <template v-if="note">
        <div class="cloudbar" v-if="note.sync.kind==='missing'">
          清单中未找到原件，本机稿已保留。请先到网页核对。
          <button @click="restoreCopy(note.fields)" :disabled="busy">另存为新笔记</button>
          <button @click="exportDocs('images')">导出 ZIP</button>
        </div>
        <div class="cloudbar" v-else-if="scope==='pending' || note.sync.copies || ['invalid','asset','retry'].includes(note.sync.kind)">
          <span>{{ kinds[note.sync.kind] }}{{note.sync.copies?' · 副本（版本→云端编号）'+note.sync.copies:''}}
            {{ note.sync.kind==='invalid'?' · 请检查目录、类型和标签':note.sync.kind==='asset'?' · 图片校验或上传失败':'' }}</span>
          <button v-if="cloud && status.writable && !note.remote" :disabled="syncing||!status.online||status.expired" @click="sync(false,note.id)">重试本篇</button>
          <button @click="exportDocs('images')">导出本篇 ZIP</button>
        </div>
        <div v-if="missingImages.length" class="cloudbar" :title="missingImages.join('\n')">
          {{missingImages.length}} 张图片未缓存或归属待核对，已保留引用
          <button v-if="status.protocol===1" :disabled="busy||syncing||!status.online||status.expired" @click="loadImages">下载本篇图片</button>
        </div>
        <section class="heading" @compositionstart.capture="composingMeta=true" @compositionend.capture="composingMeta=false">
          <input
            class="title"
            v-model="note.fields.title"
            :disabled="locked"
            maxlength="200"
            @input="edit"
            placeholder="未命名笔记"
          />
          <div class="meta">
            <select v-model="note.fields.folderId" :disabled="locked" @change="edit">
              <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
            </select>
            <select v-model="note.fields.noteType" :disabled="locked" @change="edit">
              <option v-for="t in types" :value="t.id" :key="t.id">{{ t.name }}</option>
            </select>
            <input v-model="tags" list="tag-options" :disabled="locked" placeholder="标签，逗号分隔" @input="edit" />
            <div class="spacer"></div>
            <button
              :disabled="locked"
              :class="{ active: note.fields.top }"
              @click="
                note.fields.top = !note.fields.top;
                edit()
              "
            >
              {{ note.fields.top ? '取消置顶' : '置顶' }}
            </button>
            <button :disabled="!!note.remote" @click="trash">
              {{ note.fields.deleted ? '还原' : '移入回收站' }}
            </button>
          </div>
          <button class="warn wide" v-if="note.remote" @click="review">
            本机和{{cloud?'网页':'模拟网页'}}有不同修改，点击对照处理
          </button>
        </section>
        <Editor
          :key="key"
          ref="editor"
          :locked="locked"
          :repo="repo"
          :content="note.fields.content"
          :class="'pattern-'+(['dot','grid','star','cloud','ruled'].includes(status.prefs.background||'')?status.prefs.background:'none')"
          :dark="!!status.prefs.dark"
          :cloud-id="activeCloud&&note.serverId?note.serverId:undefined" :title="note.fields.title" :note-type="note.fields.noteType"
          :blocked="!!panel||syncing" :configured="configured" @action="tools" @accepted="accepted"
          @edited="edit"
          @error="report"
        />
        <footer>
          <span>本机版本 {{ note.rev }}　·　{{cloud ? status.protocol===0 ? (note.serverId?'已关联云端':'仅本机'):'云端版本 '+note.cloud:'模拟端版本 '+note.cloud}}</span>
          <span v-if="note.fields.deleted">{{note.base?.deleted?'云端已回收':'仅本机回收'}}</span>
          <button v-if="note.fields.deleted&&cloud&&status.writable&&clean" :disabled="syncing||busy||!status.online||status.expired" @click="historyAction('erase')">永久删除</button>
          <button v-if="cloud" :disabled="!note.serverId||!status.online||syncing||status.expired" @click="onlineAction('history')">云端历史</button>
          <button v-else :disabled="!note.serverId" @click="simulate"><EditPen />模拟网页修改</button>
          <button @click="flush().catch(report)">保存　Ctrl + S</button>
        </footer>
      </template>
      <div v-else class="empty">
        <Notebook />
        <h2>选一篇笔记，继续写</h2>
        <button class="primary" @click="create">新建笔记</button>
      </div>
    </article>
    <div v-if="panel" class="overlay" :class="{drawer:panel==='tools'}" @click.self="closePanel">
      <section class="modal" :class="{widepanel:['models','plugins','tools','diagrams'].includes(panel)}" role="dialog">
        <button class="close" @click="closePanel">关闭</button>
        <template v-if="panel==='batch'">
          <h2>{{ action==='move'?'移动':'回收' }}本页选中的 {{ selected.length }} 篇笔记</h2>
          <select v-if="action==='move'" v-model="batchFolder" aria-label="目标目录">
            <option v-for="f in folders" :key="f.id" :value="f.id">{{f.name}}</option>
          </select>
          <p v-for="row in selected" :key="row.uid">{{row.title||'未命名笔记'}} · #{{row.id}}</p>
          <button @click="closePanel">取消</button>
          <button class="primary" :disabled="busy||!selected.length" @click="runBatch()">确认{{ action==='move'?'移动':'回收' }}</button>
        </template>
        <template v-if="panel==='results'">
          <h2>本机整理结果</h2>
          <p>完成 {{ results.filter(r=>!r.error).length }} / {{results.length}} 篇</p>
          <p v-for="r in results" :key="r.uid">
            {{r.title||'未命名笔记'}} · #{{r.id}} · {{r.error||'已完成'}}
            <button v-if="r.error" :disabled="busy" @click="runBatch(r)">单篇重试</button>
          </p>
        </template>
        <Catalog v-if="panel==='catalog'||panel==='typePlugins'" :initial-type="panel==='typePlugins'?note?.fields.noteType:undefined" :repo="repo" :status="status" :busy="busy" @error="report" @apply="catalogEdit" @filter="scope='all'; folder=term=panel=''; tag=$event" />
        <Home v-if="panel==='home'" :repo="repo" :status="status" :busy="busy||syncing" @open="homeNote" @equip="equip" @checkin="onlineAction('checkin')" />
        <Guide v-if="panel==='guide'" :repo="repo" :replay="replay" @done="closePanel"/>
        <Diagrams v-if="panel==='diagrams'" :rows="selected" :repo="repo" :online="activeCloud" :dark="!!status.prefs.dark"/>
        <Account v-if="panel==='account'" @apply="Object.assign(status.prefs,$event);preference()" />
        <div v-if="panel==='models'||panel==='plugins'" class="shared">
          <Models v-if="panel==='models'"/><Market v-else/>
        </div>
        <Online v-if="panel==='tools'" :anchor="anchor" :cloud-id="anchor&&note?.serverId||undefined" :action="quick" :instruction="instruction" :extension="extension"
          :type="account.profile?.noteTypes?.items.find(t=>t.id===note?.fields.noteType)" :pending="dirty||!clean"
          @models="panel='models'" @apply="applyResult" />
        <template v-if="panel === 'settings'">
          <button @click="replay=true;panel='guide'">回看入门引导</button>
          <button v-if="cloud" @click="panel='diagrams'">逻辑图库</button>
          <div v-if="cloud">
          <button :disabled="!activeCloud" @click="panel='account'">账号资料与同步偏好</button>
          <button :disabled="!activeCloud" @click="panel='models'">模型与功能分配</button>
          </div>
          <small>Ctrl + N 新建　Ctrl + F 搜索　Ctrl + ↑ / ↓ 切篇　Ctrl + S 保存　Esc 关闭</small>
          <h2>本机与同步</h2>
          <template v-if="cloud">
            <p>{{status.name}} · HTTPS · 47.121.202.205<br />{{ serviceLabel(status) }}</p>
            <button v-if="status.prefs.upload" :disabled="busy||syncing" @click="requestUpload(false)">关闭本账号自动上传</button>
            <button v-else-if="status.canPush" :disabled="busy||syncing||!status.online||status.expired||!status.complete" @click="requestUpload(true)">核对旧稿并开启上传</button>
            <button v-if="status.held" :disabled="!status.writable||busy||syncing||!status.online||status.expired" @click="settle">重新核算 {{ status.held }} 份已提交稿件</button>
            <p v-if="status.catalog?.missing">云端清单中有 {{ status.catalog.missing }} 篇旧笔记已找不到。本机保留了这些笔记，请在网页核对。</p>
            <button :disabled="!status.online||status.checkedIn||syncing||status.expired" @click="onlineAction('checkin')">{{status.checkedIn?'今日已签到':'在线签到'}}</button>
            <button @click="panel='reauth'">重新验证</button>
          </template>
          <p v-else>正在使用内置模拟端，草稿与云端账号隔离。</p>
          <p>
            已下载 {{ status.downloaded }} / {{ status.total }} 篇　·　{{ status.pending }} 篇待同步　·　{{
              status.conflicts
            }}
            篇冲突
          </p>
          <p>
            最近同步 {{ status.last ? date(status.last) : '尚未同步' }}　·　{{cloud?'账号成长':'模拟写作'}} {{ status.xp }} XP　·　{{
              status.events
            }}
            条待核算
          </p>
          <button
            @click="
              panel = '';
              sync(true)
            "
            :disabled="!status.online"
          >
            立即同步</button
          ><button @click="toggle">{{ status.online ? '暂停同步' : '恢复连接' }}</button>
          <hr />
          <label><input type="checkbox" v-model="status.prefs.dark" @change="preference" /> 深色模式</label>
          <select v-model="status.prefs.font" @change="preference">
            <option :value="undefined">默认字体</option>
            <option v-for="font in EDITOR_FONTS" :key="font.key" :value="font.key" :style="{fontFamily:font.stack}">{{font.name}}</option>
          </select>
          <label
            >字号
            <input type="range" min="12" max="26" v-model.number="status.prefs.size" @change="preference" />
            {{ status.prefs.size || 17 }}</label
          >
          <hr />
          <label v-if="!cloud||status.protocol===1"
            ><input type="checkbox" v-model="status.prefs.download" @change="preference" />
            下载已授权图片供离线使用</label
          >
          <p>本机图片 {{ (status.bytes / 1048576).toFixed(2) }} MB。仅清理可重新下载的缓存。</p>
          <button @click="utility('cache')">清理缓存</button
          ><button @click="utility('backup')">加密备份</button>
          <button @click="utility('backups')">查看备份</button>
          <button @click="utility('diagnostics')">导出脱敏诊断</button>
          <button @click="utility('reindex')">重建索引</button
          ><button @click="utility('recoveries')">合并前的原稿</button>
        </template>
        <template v-if="panel==='inventory'">
          <h2>核对本账号的旧稿</h2>
          <p>开启后会自动提交旧稿和后续更改，包括移入回收站。已有的副本独立保留，待核对的原件不会自动重建。可先取消并导出待同步 ZIP。</p>
          <p v-if="!inventory.length">没有旧稿或副本记录。</p>
          <p v-for="item in inventory" :key="item.uid">
            {{item.title||'未命名笔记'}} · 本机 #{{item.id}} · 版本 {{item.rev}} · {{kinds[item.kind]}}
            <br v-if="item.copies" /><small v-if="item.copies">副本（版本→云端编号）{{item.copies}}</small>
          </p>
          <button @click="closePanel">取消</button>
          <button :disabled="busy||syncing" class="primary" @click="confirmUpload">已核对，允许自动上传</button>
        </template>
        <template v-if="panel==='reauth'"><h2>验证当前账号</h2>
          <p>请使用原账号登录以恢复同步。切换账号请先退出。</p>
          <SignIn verify :busy="busy" @submit="verify" />
        </template>
        <template v-if="panel==='copy'">
          <h2>另存云端副本</h2>
          <p>以「副本 · {{note?.fields.title}}」新建一篇云端笔记，发送标题、正文、目录、标签和类型。原文不变，本机待同步稿仍将保留。旧服务会按今天的新建记录统计字数。含本机图片的文稿请先导出 ZIP。</p>
          <button @click="closePanel">取消</button>
          <button class="primary" :disabled="busy||syncing" @click="onlineAction('copy')">确认创建副本</button>
        </template>
        <template v-if="panel==='history'">
          <h2>云端历史</h2>
          <p v-if="!history.length">暂无历史快照</p>
          <p v-if="status.protocol!==1">当前服务只提供历史清单。</p>
          <p v-for="h in history" :key="h.id">{{h.createTime}} · {{h.title}} · {{h.wordCount}} 字 · {{h.source}}
            <button v-if="status.protocol===1" :disabled="busy" @click="historyAction('historyPreview',h.id)">查看</button>
          </p>
          <section v-if="historyPreview&&note">
            <h3>{{historyPreview.title}}</h3>
            <details open><summary>历史正文</summary><pre>{{historyPreview.content}}</pre></details>
            <details><summary>对照当前稿（− 当前　＋ 历史）</summary>
              <pre v-if="historyDiff"><span v-for="(part,i) in historyDiff" :key="i" :class="{added:part.added,removed:part.removed}">{{(part.added?'＋ ':part.removed?'− ':'')+part.value}}</span></pre>
              <pre v-else>{{note.fields.content}}</pre>
            </details>
            <button :disabled="busy" @click="restoreCopy({...note.fields,title:historyPreview.title,content:historyPreview.content})">另存为新笔记</button>
            <button :disabled="busy||!clean||!status.writable||note.fields.deleted" @click="historyAction('restoreHistory',historyPreview.id)">恢复此版本</button>
          </section>
        </template>
        <template v-if="panel === 'export'">
          <h2>导出笔记</h2>
          <p>导出的是明文副本，请妥善保管。ZIP 会包含已保存的图片，缺失资源列在清单中。</p>
          <template v-if="note"
            ><button @click="exportDocs('md')">Markdown</button><button @click="exportDocs('txt')">TXT</button
            ><button @click="exportDocs('images')">本篇含图片 ZIP</button></template
          >
          <button @click="exportDocs('all')">全部正常笔记 ZIP</button
          ><button v-if="status.pending" @click="exportDocs('pending')">待同步 ZIP</button>
        </template>
        <template v-if="panel === 'import'">
          <h2>导入文档</h2>
          <p>每个文档新建一篇同名笔记，保留已有笔记。图片路径只保留原文。</p>
          <select v-model="destination">
            <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
          </select>
          <select v-model="category">
            <option v-for="t in types" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select>
          <p v-for="(file, i) in imports" :key="i">
            {{ file.name }}　{{ file.done ? '已导入' : file.error || '待导入' }}
          </p>
          <button class="primary" :disabled="busy" @click="importDocs">导入未完成项</button>
        </template>
        <template v-if="panel === 'logout'">
          <h2>退出本机账号</h2>
          <p>有 {{ status.pending }} 篇待同步。退出后保留加密副本，下次登录同一账号可继续。</p>
          <button @click="panel = ''">取消</button><button @click="logout()">保留副本退出</button>
          <button v-if="!cloud||status.writable" class="primary" :disabled="syncing" @click="logout(true)">先同步再退出</button>
        </template>
        <template v-if="panel === 'remote'">
          <h2>模拟网页修改</h2>
          <p>这里编辑的是模拟端版本 {{ remote.version }}。恢复连接后会和本机稿进行三方合并。</p>
          <textarea v-model="remote.content" rows="12"></textarea
          ><button class="primary" @click="submitRemote">保存到模拟端</button>
        </template>
        <template v-if="panel === 'conflict' && preview">
          <h2>对照修改</h2>
          <section v-for="(c, i) in conflicts" :key="i">
            <strong>{{ i + 1 }} · {{ c.field }}</strong>
            <details>
              <summary>共同原文</summary>
              <pre>{{ c.base }}</pre>
            </details>
            <div class="sides">
              <button :class="{ active: choices[i] === 'local' }" @click="choose(i, 'local')">
                用本机
                <pre>{{ c.local || '（删除）' }}</pre>
              </button>
              <button :class="{ active: choices[i] === 'remote' }" @click="choose(i, 'remote')">
                {{cloud?'用网页端':'用模拟端'}}
                <pre>{{ c.remote || '（删除）' }}</pre>
              </button>
            </div>
            <button
              v-if="c.field === '正文'"
              :class="{ active: choices[i] === 'both' }"
              @click="choose(i, 'both')"
            >
              保留两段
            </button>
          </section>
          <p>合并预览 · 可在确认前编辑正文</p>
          <textarea
            rows="7"
            :disabled="conflicts.some((_, i) => !choices[i])"
            v-model="preview.content"
            @input="draftChanged"
          ></textarea>
          <button @click="closePanel">稍后处理</button>
          <button class="primary" :disabled="busy || conflicts.some((_, i) => !choices[i])" @click="resolve">
            保留原稿并保存合并结果
          </button>
        </template>
        <template v-if="panel === 'backups'">
          <h2>加密备份</h2>
          <p>点选备份查阅正文，可逐篇恢复为新笔记。现有笔记和待同步记录保持不变。</p>
          <p v-if="!archives.length">尚未创建备份</p>
          <button v-for="time in archives" :key="time" @click="readBackup(time)">
            {{ new Date(time).toLocaleString() }}
          </button>
        </template>
        <template v-if="panel === 'recoveries'"
          ><h2>可恢复的本机原稿</h2>
          <p v-if="!backups.length">暂无记录</p>
          <p v-for="(b, i) in backups" :key="i">
            {{ date(b.time) }} · {{ b.fields.title }}
            <button @click="restoreCopy(b.fields)">恢复为新笔记</button>
          </p>
        </template>
      </section>
    </div>
  </main>
</template>
