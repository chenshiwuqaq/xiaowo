<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import ExtensionCenter from '@/components/market/ExtensionCenter.vue'
import PluginLibrary from '@/components/market/PluginLibrary.vue'
import AiPluginEditorDialog from '@/components/market/AiPluginEditorDialog.vue'
import ExtensionDetailDialog from '@/components/market/ExtensionDetailDialog.vue'
import DeveloperCenter from '@/components/market/DeveloperCenter.vue'
import AppSelect from '@/components/common/AppSelect.vue'
import { groupReleases } from '@/components/market/extensionGroups'
import { extensionApi, type Release } from '@/api/extensions'
import { kindOfMarketLabel } from '@/components/market/pluginKinds'
import { useUserStore } from '@/stores/user'
import { aiToolApi, marketApi } from '@/api'
import { ElMessage } from 'element-plus'
import type { MarketPlugin, MarketPluginDetail, MarketRankings } from '@/api/types'
import PluginCard from '@/components/market/PluginCard.vue'
import PluginDetailDialog from '@/components/market/PluginDetailDialog.vue'
import PublishDialog from '@/components/market/PublishDialog.vue'

const route = useRoute()
const account=useUserStore()
const create=ref<'prompt'|'xw'|null>(null)
const extension=ref<Release|null>(null)
const panels = [
  { id: 'classic', label: '发现插件' },
  { id: 'installed', label: '已安装' },
  { id: 'developer', label: '我的创作' },
  { id: 'connections', label: '服务连接' },
  { id: 'logs', label: '调用记录' },
] as const
const panel = computed(() => panels.find(p => p.id === route.query.panel)?.id ?? 'classic')
const purposes=['知识整理','阅读摘录','写作表达','检索与引用','格式与导出','外部服务']
const CATEGORIES = [{value:-1,label:'全部用途'},...purposes.map((label,i)=>({label,value:i+10}))]
const kinds=[{value:'',label:'全部技术类型'},{value:'v2',label:'站内插件 V2'},{value:'prompt',label:'提示词'},{value:'xw',label:'快捷工作流'},{value:'js',label:'JavaScript'},{value:'mcp',label:'MCP 服务'}]
const kind=ref('')
const SORTS = [
  { value: 'random', label: '随机推荐' },
  { value: 'latest', label: '最新发布' },
  { value: 'like', label: '爱心最多' },
  { value: 'comment', label: '评论最多' },
  { value: 'use', label: '使用最多' },
]

const RANKS: { key: 'byLike' | 'byComment' | 'byUse'; label: string; count: (p: MarketPlugin) => number }[] = [
  { key: 'byLike', label: '爱心榜', count: (p) => p.likeCount },
  { key: 'byComment', label: '评论榜', count: (p) => p.commentCount },
  { key: 'byUse', label: '使用榜', count: (p) => p.useCount },
]

const keyword = ref('')
const category = ref(-1)
const sort = ref('latest')
const pageNo = ref(1)
const pageSize = 12

const all=ref<MarketPlugin[]>([])
const filtered=computed(()=>{
  const q=keyword.value.trim().toLowerCase()
  const words=q.split(/\s+/)
  const list=all.value.filter(p=>{
    const text=[p.name,p.description,p.toolId,p.authorName,p.source,p.categoryName,...p.tags,p.kind==='xw'?'XW/1 快捷工作流':p.kind].join(' ').toLowerCase()
    return (!kind.value||p.kind===kind.value)&&(category.value===-1||p.category===category.value)
      && words.every(word=>text.includes(word)||(/^[一-鿿]{4,}$/.test(word)
        && word.match(/.{1,2}/g)?.every(part=>text.includes(part))))
  })
  if(sort.value==='random')return list
  const score=(p:MarketPlugin)=>sort.value==='like'?p.likeCount:sort.value==='use'?p.useCount:sort.value==='comment'?p.commentCount:Date.parse(p.createTime??'')||0
  return list.sort((a,b)=>score(b)-score(a))
})
const plugins=computed(()=>filtered.value.slice((pageNo.value-1)*pageSize,pageNo.value*pageSize))
const total=computed(()=>filtered.value.length)
watch([keyword,kind,category,sort],()=>pageNo.value=1)
const loadingList = ref(false)
const rankings = ref<MarketRankings | null>(null)
const loadingRankings = ref(false)
const busyId = ref<number | null>(null)

const detailId = ref<number | null>(null)
const publishOpen = ref(false)
const publishEditing = ref<MarketPluginDetail | null>(null)

const isRandom = computed(() => sort.value === 'random')
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const categoryOptions = CATEGORIES.map((c) => ({ value: c.value, label: c.label }))
const sortOptions = SORTS.map((s) => ({ value: s.value, label: s.label }))

function pickCategory(value: string | number) {
  category.value = Number(value)
  onCategoryChange()
}

function pickSort(value: string | number) {
  sort.value = String(value)
  onSortChange()
}

function decorate(p:MarketPlugin){
  const text=[p.name,p.description,...p.tags].join(' ')
  if(p.category<10) p.category=/摘录|阅读|读书/.test(text)?11:/文献|引用|检索/.test(text)?13:
    /排版|格式|导出/.test(text)?14:/飞书|服务/.test(text)||p.kind==='mcp'?15:/写作|表达|润色|小说/.test(text)?12:10
  p.categoryName=purposes[p.category-10]??'知识整理'
  p.kind??=kindOfMarketLabel(p.capabilityLabel)
  p.source=p.official?'官方':account.profile?.id===p.authorId?'个人':'社区'
  p.requirements=p.kind==='v2'?'站内插件 V2':p.release?(p.release.manifest.permissions.includes('network')?'联网确认':'本地运行'):
    /联网|飞书/.test(p.scope??'')?'可能联网':/模型/.test(p.scope??'')?'调用模型':p.spec?.steps.some(s=>s.target)?'组合工具':'本地运行'
  return p
}
function loadRankings(){
  const by=(key:'likeCount'|'commentCount'|'useCount')=>all.value.filter(p=>p[key]>0).sort((a,b)=>b[key]-a[key]).slice(0,5)
  rankings.value={byLike:by('likeCount'),byComment:by('commentCount'),byUse:by('useCount')}
}
let generation=0
async function refresh(){
  const ticket=++generation
  loadingList.value=true
  try{
    const [releases,first,mine]=await Promise.all([extensionApi.list(),marketApi.list({pageNo:1,pageSize:100}),aiToolApi.mine()])
    const rows=first.list
    for(let n=2;n<=Math.ceil(first.total/100);n++)rows.push(...(await marketApi.list({pageNo:n,pageSize:100})).list)
    if(ticket!==generation)return
    for(const p of rows)p.used=mine.some(t=>t.pluginId===p.pluginId)
    for(const {release:r} of groupReleases(releases.filter(x=>x.published),{})){
      const m=r.manifest
      rows.push({renderType:'text',id:-r.id,pluginId:r.pluginId,name:m.name,description:m.description,release:r,kind:m.runtime,toolId:m.id,
        authorName:r.authorName,authorId:r.authorId,official:r.official,category:0,categoryName:'',tags:[],liked:r.liked,
        likeCount:r.likeCount,commentCount:r.commentCount,useCount:r.useCount,used:releases.some(x=>x.installed&&x.pluginId===r.pluginId),createTime:r.createdAt})
    }
    const cards=rows.map(decorate)
    const byId=new Map(cards.map(p=>[p.pluginId,p]))
    for(const p of cards){
      const scopes=new Set(p.scope?.split(' · ')??[])
      for(const step of p.spec?.steps??[]){
        if(!step.target)continue
        const id=step.target.pluginId
        const child=byId.get(id)
        if(id==='builtin-delivery'||child?.release?.manifest.permissions.includes('network'))scopes.add('联网确认')
        else if(id==='builtin-references'){scopes.add('联网检索');scopes.add('个人模型');scopes.add('markdown')}
        else if(id.startsWith('builtin-'))scopes.add('选区或正文')
        else if(child?.kind==='prompt')scopes.add('个人模型（仅绑定输入）')
        else if(!child)scopes.add('需核对依赖权限')
      }
      if(scopes.size){
        p.scope=[...scopes].join(' · ')
        const requirements=[/模型/.test(p.scope)&&'调用模型',/联网|飞书/.test(p.scope)&&'联网确认',/核对依赖/.test(p.scope)&&'待核对'].filter(Boolean)
        if(requirements.length)p.requirements=requirements.join(' · ')
      }
    }
    all.value=cards
    loadRankings()
    pageNo.value=Math.min(totalPages.value,pageNo.value)
  }catch(e){ElMessage.error((e as Error).message)}
  finally{if(ticket===generation)loadingList.value=false}
}
onMounted(refresh)
watch(panel,()=>{if(panel.value==='classic')void refresh()})
function onSearch(){pageNo.value=1}
function onSortChange(){pageNo.value=1;if(isRandom.value)shuffle()}
function onCategoryChange(){pageNo.value=1}
function shuffle(){all.value=[...all.value].sort(()=>Math.random()-.5);pageNo.value=1}
function goto(n:number){pageNo.value=n}
function rankList(key:keyof MarketRankings){return rankings.value?.[key]??[]}
function openDetail(p:MarketPlugin){if(p.release)extension.value=p.release;else detailId.value=p.id}
async function toggleLike(p:MarketPlugin){
  if(busyId.value!==null)return
  busyId.value=p.id
  try{Object.assign(p,await (p.release?extensionApi.like(p.release.id):marketApi.like(p.id)));loadRankings()}
  catch(e){ElMessage.error((e as Error).message)}
  finally{busyId.value=null}
}
function onSaved(){
  if(create.value)ElMessage.success('已保存到「我的创作」。可在笔记页的插件面板中试用。')
  create.value=null;void refresh()
}
</script>

<template>
  <div class="market">
    <header class="market__head anim-fade-up">
      <div>
        <h1>插件市场</h1>
        <p class="muted">从「已安装」或「AI 助手 → 插件」打开插件页面，或为笔记添加工作流。</p>
      </div>
      <div v-if="panel === 'classic'" class="market__head-actions">
        <RouterLink class="btn" :to="{ path: '/market', query: { panel: 'developer' } }">开发者中心</RouterLink>
        <button type="button" class="btn btn--primary" @click="publishEditing = null; publishOpen = true">发布插件</button>
      </div>
    </header>

    <nav class="toolbar" aria-label="插件市场分区">
      <RouterLink v-for="p in panels" :key="p.id" class="btn btn--sm" :class="{ 'btn--primary': panel === p.id }"
        :to="{ path: '/market', query: { panel: p.id } }">{{ p.label }}</RouterLink>
    </nav>

    <PluginLibrary v-if="panel==='installed'||panel==='connections'" :mode="panel" :key="panel"/>
    <DeveloperCenter v-else-if="panel === 'developer'" />
    <ExtensionCenter v-else-if="panel !== 'classic'" :panel="panel === 'logs' ? 'logs' : 'extensions'" />
    <template v-else>
    <section class="create card">
      <div><h2>整理读书摘录</h2><p class="muted">去空行、去重、加标题。用示例选区试一遍，无需模型。</p></div>
      <div class="toolbar"><button class="btn" @click="create='prompt'">＋ 提示词</button>
        <button class="btn btn--primary" @click="create='xw'">＋ 快捷工作流</button></div>
    </section>
    <AiPluginEditorDialog v-if="create" :open="true" :kind="create" :editing="null" @saved="onSaved" @close="create=null"/>
    <ExtensionDetailDialog :release="extension" interactive @changed="refresh" @close="extension=null"/>
    <!-- 工具栏 -->
    <div class="toolbar anim-fade-up">
      <div class="toolbar__search">
        <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
          <circle cx="11" cy="11" r="6.5" />
          <path d="M20 20l-4.2-4.2" />
        </svg>
        <input
          v-model="keyword"
          class="toolbar__input"
          type="text"
          placeholder="按名称 / ID / 标签 / 作者搜索"
          @keyup.enter="onSearch"
        />
        <button type="button" class="btn btn--sm" @click="onSearch">搜索</button>
      </div>
      <AppSelect class="toolbar__select" :model-value="category" :options="categoryOptions" aria-label="类型" @update:model-value="pickCategory" />
      <AppSelect class="toolbar__select" :model-value="kind" :options="kinds" aria-label="高级筛选" @update:model-value="kind=String($event)"/>
      <AppSelect class="toolbar__select" :model-value="sort" :options="sortOptions" aria-label="排序" @update:model-value="pickSort" />
      <button v-if="isRandom" type="button" class="btn toolbar__shuffle" @click="shuffle">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M4 7h3.5c3 0 5 10 8 10H20M20 7h-4.5c-1.3 0-2.4.5-3.2 1.4M17 4l3 3-3 3M17 14l3 3-3 3" />
        </svg>
        换一批
      </button>
    </div>

    <!-- 卡片网格 -->
    <p v-if="loadingList" class="muted market__hint">加载插件…</p>
    <template v-else>
      <div v-if="plugins.length" class="grid">
        <PluginCard
          v-for="p in plugins"
          :key="p.id"
          :plugin="p"
          :busy="busyId === p.id"
          @open="openDetail"
          @like="toggleLike"
          @use="openDetail"
        />
      </div>
      <div v-else class="empty card">
        <p class="empty__title">这里还空着</p>
        <p class="muted">没有找到匹配的插件，换个关键词或分类试试，或者发布第一个插件。</p>
      </div>
    </template>

    <!-- 分页 / 换一批 -->
    <div v-if="!loadingList && plugins.length" class="pager">
      <template v-if="isRandom">
        <button type="button" class="btn" @click="shuffle">再换一批</button>
      </template>
      <template v-if="totalPages>1">
        <button type="button" class="btn btn--sm" :disabled="pageNo <= 1" @click="goto(pageNo - 1)">上一页</button>
        <span class="muted pager__info">第 {{ pageNo }} / {{ totalPages }} 页 · 共 {{ total }} 个</span>
        <button type="button" class="btn btn--sm" :disabled="pageNo >= totalPages" @click="goto(pageNo + 1)">下一页</button>
      </template>
    </div>

    <!-- 排行榜 -->
    <section v-if="all.length" class="card ranks anim-fade-up">
      <template v-if="loadingRankings">
        <div v-for="n in 3" :key="n" class="skeleton" style="height: 160px"></div>
      </template>
      <template v-else-if="rankings">
        <div v-for="rank in RANKS" :key="rank.key" class="rank">
          <h2 class="rank__title">{{ rank.label }}</h2>
          <ol v-if="rankList(rank.key).length" class="rank__list">
            <li v-for="(p, i) in rankList(rank.key).slice(0, 5)" :key="p.id">
              <button type="button" class="rank__item" @click="openDetail(p)">
                <span class="rank__no" :class="{ 'rank__no--top': i < 3 }">{{ i + 1 }}</span>
                <span class="rank__name">{{ p.name }}</span>
                <span class="rank__count metric">{{ rank.count(p) }}</span>
              </button>
            </li>
          </ol>
          <p v-else class="muted rank__empty">还没有上榜插件</p>
        </div>
      </template>
    </section>

    <PluginDetailDialog :resolved-scope="all.find(p=>p.id===detailId)?.scope" :plugin-id="detailId" @close="detailId = null" @changed="refresh" />
    <PublishDialog :open="publishOpen" :editing="publishEditing" @close="publishOpen = false" @saved="onSaved" />
    </template>
  </div>
</template>

<style scoped>
.create{display:flex;align-items:center;flex-wrap:wrap;justify-content:space-between;gap:12px;padding:var(--sp-4) var(--sp-5);background:linear-gradient(105deg,var(--brand-soft),var(--paper-surface))}
.create h2{font-size:16px}.create p{font-size:13px;margin-top:5px}

.market {
  max-width: 1180px;
  margin: 0 auto;
  padding: var(--sp-6) var(--sp-5) var(--sp-8);
  display: flex;
  flex-direction: column;
  gap: var(--sp-5);
}

.market__head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--sp-4);
  flex-wrap: wrap;
}

.market__head h1 {
  font-size: 24px;
  letter-spacing: -0.02em;
}

.market__head p {
  margin-top: var(--sp-1);
  font-size: 13px;
}

.market__head-actions {
  display: flex;
  gap: var(--sp-2);
}

.ranks {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: var(--sp-5);
}

.rank__title {
  font-size: 14px;
  margin-bottom: var(--sp-3);
}

.rank__list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 6px;
}

.rank__item {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  width: 100%;
  padding: 6px 8px;
  border: 0;
  border-radius: var(--r-md);
  background: transparent;
  color: var(--ink);
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.rank__item:hover {
  background: var(--brand-soft);
}

.rank__no {
  width: 20px;
  height: 20px;
  display: grid;
  place-items: center;
  border-radius: 6px;
  background: var(--paper-muted);
  color: var(--ink-3);
  font-size: 12px;
  font-weight: 700;
  flex: none;
}

.rank__no--top {
  background: var(--brand-soft-strong);
  color: var(--brand-text);
}

.rank__name {
  flex: 1;
  min-width: 0;
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.rank__count {
  font-size: 12px;
  color: var(--ink-3);
}

.rank__empty {
  font-size: 12px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  flex-wrap: wrap;
}

.toolbar__search {
  flex: 1;
  min-width: 220px;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 36px;
  padding: 0 var(--sp-3);
  border: 1px solid var(--paper-line);
  border-radius: var(--r-md);
  background: var(--paper-surface);
  color: var(--ink-3);
}

.toolbar__search:focus-within {
  border-color: var(--brand-base);
  box-shadow: 0 0 0 3px var(--brand-soft);
}

.toolbar__input {
  flex: 1;
  min-width: 0;
  border: 0;
  background: transparent;
  color: var(--ink);
  font: inherit;
  font-size: 13px;
}

.toolbar__input:focus {
  outline: none;
}

.toolbar__select {
  flex: none;
  width: 136px;
}

.toolbar__shuffle {
  height: 36px;
}

.market__hint {
  font-size: 13px;
}

.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 260px), 1fr));
  gap: var(--sp-4);
}

.empty {
  text-align: center;
  padding: var(--sp-7) var(--sp-5);
}

.empty__title {
  font-size: 16px;
  font-weight: 700;
  margin-bottom: var(--sp-1);
}

.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--sp-3);
}

.pager__info {
  font-size: 12px;
}

@media (max-width: 860px) {
  .ranks {
    grid-template-columns: 1fr;
  }
}
/* Scope narrow navigation and modal stacking to this route. */
:global(main.main:has(.market .overlay)){z-index:30}
:global(body:has(.market .overlay)){overflow:hidden}
.market :deep(.overlay){grid-template-columns:minmax(0,1fr);overscroll-behavior:contain}
@media(max-width:700px){
  :global(body:has(.market) .topbar){flex-wrap:wrap;padding:8px 14px;gap:6px}
  :global(body:has(.market) .nav){order:3;flex-basis:100%;justify-content:space-between;margin:0}
  :global(body:has(.market) .nav__item){white-space:nowrap;padding:5px 10px}
  .market{padding:16px 12px;gap:14px}
  .market__head{gap:10px}.market__head h1{font-size:20px}
  .market__head p{display:none}
  .market__head-actions{gap:4px}
  .market__head-actions .btn{padding-inline:9px;font-size:12px}
  .market nav.toolbar{flex-wrap:nowrap;overflow-x:auto;gap:3px}
  .market nav.toolbar .btn{white-space:nowrap;padding-inline:7px;flex:none}
  .create{padding:14px}
  .toolbar__search{flex-basis:100%}
  .toolbar__select{width:calc((100% - 16px)/3);min-width:0}
  .market :deep(.overlay){padding:8px}
}
</style>
