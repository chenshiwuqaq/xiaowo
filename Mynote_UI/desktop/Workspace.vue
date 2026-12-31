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
  House,
  Grid,
  SwitchButton,
  MagicStick,
} from '@element-plus/icons-vue'
import { EDITOR_FONTS, editorFont } from '../src/utils/editorFonts'
import { computed, watch, defineAsyncComponent, onMounted, onUnmounted, ref } from 'vue'
import { bindAccount, account } from './bridge'
import Guide from './Guide.vue'
import UpdateNotice from './UpdateNotice.vue'
import { version as appVersion } from '../src-tauri/tauri.conf.json'
const updater = ref<InstanceType<typeof UpdateNotice>>()
const Diagrams = defineAsyncComponent(() => import('./Diagrams.vue'))
import Account from './Account.vue'
import LoginView from '../src/views/LoginView.vue'
import { invoke } from '@tauri-apps/api/core'
import { useThemeStore } from '../src/stores/theme'
import { useRouter, useRoute } from 'vue-router'
import { configureAuth, mediaUrl, settings } from './bridge'
import { nextTick } from 'vue'
const Market = defineAsyncComponent(() => import('../src/views/MarketView.vue'))
import { kinds, noteLabel, serviceLabel } from './syncState'
import Home from './Home.vue'
import Catalog from './Catalog.vue'
import { diffLines } from 'diff'
import { aiApi } from '../src/api'
import type { Anchor } from './review'
const Online = defineAsyncComponent(() => import('./Online.vue'))
import SignIn from './SignIn.vue'
import type { Folder } from './repository'
import Editor from './Editor.vue'
import { useWorkspace } from './useWorkspace'
const {
  withSavedWorkspace,
  accepted,
  applyResult,
  noteScope,
  dirty,
  homeNote,
  equip,
  catalogEdit,
  historyAction,
  historyPreview,
  multi,
  selected,
  results,
  action,
  batchFolder,
  selectRow,
  selectPage,
  clearSelection,
  prepareBatch,
  runBatch,
  composingMeta,
  kind,
  inventory,
  requestUpload,
  confirmUpload,
  missingImages,
  loadImages,
  settle,
  closePanel,
  cloud,
  syncing,
  networkError,
  history,
  verify,
  onlineAction,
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
  review,
  choose,
  resolve,
  preference,
  utility,
  restoreCopy,
  page,
} = useWorkspace()
const theme = useThemeStore()
const menus = [
  { id: 'home', name: '首页', icon: House },
  { id: 'notes', name: '笔记', icon: Notebook },
  { id: 'plugins', name: '插件市场', icon: Grid },
  { id: 'settings', name: '设置', icon: Setting },
] as const
type View = (typeof menus)[number]['id']
const view = ref<View>('home'),
  section = ref('profile'),
  assistant = ref(false),
  localSpaces = ref<number[]>([])
const activeCloud = computed(() => cloud.value && !!status.value?.online && !status.value.expired)
const extension = ref<number>()
configureAuth(async (username, password) => {
  await login(3, { username, password })
  if (!repo.value) {
    const message = error.value
    error.value = ''
    throw Error(message || '登录失败，请重试')
  }
})
watch([repo, loaded], async ([r, ready]) => {
  if (r || !ready) return
  try {
    localSpaces.value = await invoke<number[]>('workspace', { op: 'localSpaces', session: '', q: {} })
  } catch {
    localSpaces.value = []
  }
})
watch(
  repo,
  (r) => {
    bindAccount(r)
    view.value = 'home'
    assistant.value = false
    section.value = r?.account === 3 ? 'profile' : 'device'
    theme.customBgUrl = ''
  },
  { flush: 'sync' },
)
watch(
  () => status.value?.growth,
  (g) => {
    if (g) account.applyGrowth(g)
  },
)
function restoreTheme() {
  const p = status.value?.prefs
  theme.radius = p?.radius ?? 16
  theme.mascot = p?.mascot ?? 'lantern'
  theme.particle = p?.particle ?? true
  theme.syncFromServer({
    themeColor: p?.brand || '#C06A46',
    themeMode: p?.dark ? 'dark' : 'light',
    noteBg: p?.background || 'paper',
    editorFont: p?.font,
    fontSize: p?.size,
  })
}
watch(() => JSON.stringify(status.value?.prefs), restoreTheme, { immediate: true })
async function applyAppearance(event: Event) {
  const p = (event as CustomEvent<ReturnType<typeof settings>>).detail
  if (!repo.value || !status.value) return
  const prefs = {
    ...status.value.prefs,
    brand: p.themeColor,
    dark: p.themeMode === 'dark',
    background: p.noteBg,
    font: p.editorFont,
    size: p.fontSize,
    radius: theme.radius,
    mascot: theme.mascot,
    particle: theme.particle,
  }
  const r = repo.value
  try {
    await r.call('prefs', prefs)
    if (r === repo.value && status.value) status.value.prefs = prefs
  } catch (e) {
    if (r === repo.value) report(e)
  }
}
onMounted(() => window.addEventListener('saved-appearance', applyAppearance))
onUnmounted(() => window.removeEventListener('saved-appearance', applyAppearance))
watch(
  () => note.value?.uid,
  () => {
    assistant.value = false
    anchor.value = undefined
  },
)
async function go(dest: View, tab?: string) {
  const r = repo.value
  if (!r || panel.value || busy.value) return false
  try {
    await flush()
  } catch (e) {
    report(e)
    return false
  }
  if (r !== repo.value || dirty.value || panel.value) return false
  if (dest !== 'notes') assistant.value = false
  if ((dest !== 'plugins' && route.path === '/market') || route.path === '/settings') void router.replace('/')
  if (tab) section.value = tab
  view.value = dest
  await nextTick()
  return true
}
async function openRecent(item: { uid: string; id: number }) {
  if (await go('notes')) await homeNote(item)
}
async function newNote() {
  if (await go('notes')) await create()
}
function reconnect() {
  if (!cloud.value) panel.value = 'logout'
  else if (status.value?.expired) panel.value = 'reauth'
  else void toggle()
}
async function follow(url: URL) {
  if (url.pathname === '/settings') await go('settings', url.searchParams.get('section') || 'types')
  else if (url.pathname === '/market') await go('plugins')
  else if (url.pathname === '/notes' && (await go('notes'))) {
    const saved=Number(url.searchParams.get('open'))
    if(saved>0){
      const api=repo.value
      await sync()
      if(!api||repo.value!==api)return
      try{
        const local=await api.call<number>('savedNote',{serverId:saved})
        if(repo.value===api)await open(local)
      }catch(e){if(repo.value===api)report(e)}
      return
    }
    if (!note.value?.serverId || !clean.value) {
      report('请先选择一篇已同步的笔记')
      return
    }
    void tools('plugins', '', Number(url.searchParams.get('extension')) || undefined)
  }
}
const router = useRouter()
const route = useRoute()
watch(
  () => route.fullPath,
  (path) => void follow(new URL(path, location.href)),
)
function workspaceLink(event: Event) {
  void follow(new URL((event as CustomEvent<string>).detail))
}
const paperStyle = computed(() => {
  const image = mediaUrl(status.value?.prefs.background || '')
  return image ? { backgroundImage: 'url(' + image + ')', backgroundSize: 'cover' } : {}
})
onMounted(() => window.addEventListener('workspace-link', workspaceLink))
onUnmounted(() => window.removeEventListener('workspace-link', workspaceLink))
const replay = ref(false)
const draftCompletion = ref(false)
const configured = ref(false),
  anchor = ref<Anchor>(),
  quick = ref(''),
  instruction = ref('')
let aiRequest = 0
async function refreshModels() {
  const r = repo.value
  const id = ++aiRequest
  if (!r || !activeCloud.value) return
  try {
    const ai = await aiApi.status()
    if (id === aiRequest && r === repo.value && activeCloud.value) {
      configured.value = ai.configured
      draftCompletion.value = ai.draftCompletion === true
    }
  } catch {
    /* Keep editing when the model service is unavailable. */
  }
}
watch([repo, activeCloud], async ([r, online]) => {
  aiRequest++
  assistant.value = false
  configured.value = false
  draftCompletion.value = false
  anchor.value = undefined
  quick.value = instruction.value = ''
  if (r && r.account !== 3) {
    try {
      const step = await r.call<number>('deskCache', { name: 'guide' })
      if (step > 0 && r === repo.value && !panel.value) {
        replay.value = false
        panel.value = 'guide'
      }
    } catch (e) {
      if (r === repo.value) report(e)
    }
    return
  }
  if (!r || !online) return
  try {
    const p = await account.fetchProfile()
    if (r !== repo.value || !activeCloud.value) return
    if (p.guideStep > 0 && !panel.value) {
      replay.value = false
      panel.value = 'guide'
    }
    if (!status.value?.prefs.brand && view.value !== 'settings')
      await applyAppearance(new CustomEvent('saved-appearance', { detail: settings(p) }))
    await refreshModels()
  } catch {
    /* Local editing does not depend on profile or model availability. */
  }
})
async function tools(action = '', prompt = '', testId?: number) {
  extension.value = testId
  try {
    const selected = editor.value?.capture() || { selection: '' }
    const n = note.value
    await flush()
    if (
      view.value !== 'notes' ||
      n?.uid !== note.value?.uid ||
      dirty.value ||
      panel.value ||
      !activeCloud.value
    )
      return
    quick.value = action
    instruction.value = prompt
    const saved = note.value
    anchor.value =
      saved && !locked.value
        ? { uid: saved.uid, rev: saved.rev, content: saved.fields.content, ...selected }
        : undefined
    assistant.value = true
  } catch (e) {
    report(e)
  }
}
const searchBox = ref<HTMLInputElement>()
function keys(event: KeyboardEvent) {
  if (event.isComposing || !repo.value || busy.value || document.querySelector('.el-overlay,dialog[open]'))
    return
  if (panel.value) {
    if (event.key === 'Escape') void closePanel()
    return
  }
  if (event.key === 'Escape' && assistant.value) {
    assistant.value = false
    return
  }
  if (!event.ctrlKey || event.altKey || event.shiftKey) return
  const key = event.key.toLowerCase()
  if (!['f', 'n', 'arrowdown', 'arrowup'].includes(key)) return
  event.preventDefault()
  if (key === 'f') {
    assistant.value = false
    void go('notes').then(() => {
      searchBox.value?.focus()
      searchBox.value?.select()
    })
  } else if (key === 'n') void newNote()
  else if (view.value === 'notes') {
    const i = list.value.findIndex((n) => n.id === note.value?.id)
    const row = list.value[i + (key === 'arrowdown' ? 1 : -1)]
    if (row) void open(row.id)
  }
}
onMounted(() => window.addEventListener('keydown', keys, true))
onUnmounted(() => window.removeEventListener('keydown', keys, true))
function flatten(nodes: Folder[], prefix = ''): { id: string; name: string }[] {
  return nodes.flatMap((f) => [
    { id: String(f.id), name: prefix + f.name },
    ...flatten(f.children ?? [], prefix + f.name + ' / '),
  ])
}
const folders = computed(() => [
  { id: '0', name: '未分类' },
  ...(!cloud.value
    ? [
        { id: '1', name: '研究手记' },
        { id: '2', name: '生活片段' },
      ]
    : flatten(status.value?.catalog?.folders ?? [])),
])
const types = computed(
  () =>
    status.value?.catalog?.types?.items ??
    ['科研', '生活', '小说', '随笔'].map((name, i) => ({ id: i + 1, name })),
)
const historyDiff = computed(() =>
  historyPreview.value && note.value
    ? diffLines(note.value.fields.content, historyPreview.value.content, {
        timeout: 150,
        maxEditLength: 3000,
      })
    : undefined,
)
const clean = computed(() => note.value && ['confirmed', 'downloaded'].includes(note.value.sync.kind))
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
  <UpdateNotice ref="updater" :prepare="withSavedWorkspace" />
  <div class="toast" v-if="error || notice" :class="{ failure: error }">
    {{ error || notice }}
    <button v-if="error && note" @click="exportDocs('draft')">另存草稿</button>
    <button v-if="error && note" @click="flush().catch(report)">重试保存</button>
    <button @click="notice = error = ''">关闭</button>
  </div>
  <section v-if="!repo || !status" class="shared auth-screen">
    <LoginView v-if="loaded">
      <template #local>
        <button
          v-for="id in localSpaces"
          :key="id"
          type="button"
          class="btn"
          :disabled="busy || account.loading"
          @click="login(id)"
        >
          打开本机笔记 · {{ accounts[id] }}
        </button>
      </template>
    </LoginView>
    <p class="launch" v-else>正在打开栖迟…</p>
  </section>
  <main
    v-else
    class="desktop"
    :style="{ '--size': (status.prefs.size || 16) + 'px', '--face': editorFont(status.prefs.font).stack }"
  >
    <nav class="shared rail" aria-label="主导航">
      <div class="wordmark">
        <svg viewBox="0 0 44 44" width="42" height="42" aria-hidden="true">
          <rect x="1" y="1" width="42" height="42" rx="14" fill="var(--brand-base)" />
          <path d="M10 20 22 10l12 10v11a2 2 0 0 1-2 2H12a2 2 0 0 1-2-2Z" fill="#fff8ea" />
          <path d="M14 21q5-1 8 2 3-3 8-2v8q-5-1-8-2Z" fill="var(--brand-base)" />
          <path d="M22 22v10" stroke="#fff8ea" stroke-width="1.5" /></svg
        >栖迟
      </div>
      <button
        v-for="m in menus"
        :key="m.id"
        :aria-current="view === m.id ? 'page' : undefined"
        @click="go(m.id)"
      >
        <component :is="m.icon" />{{ m.name }}
      </button>
      <button
        class="sign-out"
        title="退出登录"
        aria-label="退出登录"
        @click="
          flush()
            .then(() => (panel = 'logout'))
            .catch(report)
        "
      >
        <SwitchButton />
      </button>
    </nav>
    <section class="shared page-canvas" :key="view" v-if="view !== 'notes'">
      <Home
        v-if="view === 'home'"
        :repo="repo"
        :status="status"
        :busy="busy || syncing"
        @open="openRecent"
        @create="newNote"
        @equip="equip"
        @checkin="onlineAction('checkin')"
        @notes="go('notes')"
      />
      <template v-else-if="view === 'plugins'">
        <Market v-if="activeCloud" />
        <div v-else class="connect-card card">
          <Grid />
          <h2>插件市场</h2>
          <p>连接账号后可浏览和管理插件。</p>
          <button class="btn btn--primary" @click="reconnect">
            {{ !cloud ? '切换账号' : status.expired ? '重新验证' : '恢复连接' }}
          </button>
        </div>
      </template>
      <Account
        v-else
        v-model:section="section"
        :active="activeCloud"
        :name="status.name || accounts[repo.account] || ''"
        :cloud="cloud"
        @connect="reconnect"
        @guide="
          replay = true;
          panel = 'guide'
        "
        @refresh="refreshModels"
        @restore="restoreTheme"
      >
        <template #types
          ><button class="btn" @click="panel = 'typePlugins'">管理笔记类型与插件</button></template
        >
        <template #device>
          <div class="device">
            <section class="card app-version">
              <div><strong>栖迟 Windows 版</strong>　{{ appVersion }}</div>
              <button class="btn" :disabled="busy || updater?.checking" @click="updater?.check()">
                {{ updater?.checking ? '检查中…' : '检查更新' }}
              </button>
            </section>
            <section class="card">
              <h2>本机与同步</h2>
              <div class="metrics">
                <div>
                  <strong>{{ status.downloaded }}</strong
                  >已下载
                </div>
                <div>
                  <strong>{{ status.pending }}</strong
                  >待同步
                </div>
                <div>
                  <strong>{{ status.conflicts }}</strong
                  >待核对
                </div>
              </div>
              <template v-if="cloud">
                <p>{{ serviceLabel(status) }}</p>
                <button
                  class="btn"
                  v-if="status.prefs.upload"
                  :disabled="busy || syncing"
                  @click="requestUpload(false)"
                >
                  关闭本账号自动上传
                </button>
                <button
                  class="btn"
                  v-else-if="status.canPush"
                  :disabled="busy || syncing || !status.online || status.expired || !status.complete"
                  @click="requestUpload(true)"
                >
                  核对旧稿并开启上传
                </button>
                <button
                  class="btn"
                  v-if="status.held"
                  :disabled="!status.writable || busy || syncing || !status.online || status.expired"
                  @click="settle"
                >
                  重新核算 {{ status.held }} 份已提交稿件
                </button>
                <p v-if="status.catalog?.missing">
                  云端清单中有
                  {{ status.catalog.missing }} 篇旧笔记已找不到。本机保留了这些笔记，请在网页核对。
                </p>
                <button
                  class="btn"
                  :disabled="!status.online || status.checkedIn || syncing || status.expired"
                  @click="onlineAction('checkin')"
                >
                  {{ status.checkedIn ? '今日已签到' : '在线签到' }}
                </button>
                <button class="btn" @click="panel = 'reauth'">重新验证</button>
                <p>最近同步 {{ status.last ? date(status.last) : '尚未同步' }}</p>
                <button class="btn" @click="sync(true)" :disabled="!status.online || syncing">
                  立即同步
                </button>
                <button class="btn" @click="toggle">{{ status.online ? '暂停同步' : '恢复连接' }}</button>
              </template>
            </section>
            <section class="card" v-if="!activeCloud">
              <h2>本机外观</h2>
              <label
                ><input type="checkbox" v-model="status.prefs.dark" @change="preference" /> 深色模式</label
              >
              <select v-model="status.prefs.font" @change="preference">
                <option :value="undefined">默认字体</option>
                <option
                  v-for="font in EDITOR_FONTS"
                  :key="font.key"
                  :value="font.key"
                  :style="{ fontFamily: font.stack }"
                >
                  {{ font.name }}
                </option>
              </select>
              <label
                >字号
                <input
                  type="range"
                  min="12"
                  max="26"
                  v-model.number="status.prefs.size"
                  @change="preference"
                />
                {{ status.prefs.size || 17 }}</label
              >
            </section>
            <section class="card">
              <h2>存储与备份</h2>
              <label v-if="!cloud || status.protocol === 1"
                ><input type="checkbox" v-model="status.prefs.download" @change="preference" />
                下载已授权图片供离线使用</label
              >
              <p>本机图片 {{ (status.bytes / 1048576).toFixed(2) }} MB。仅清理可重新下载的缓存。</p>
              <button class="btn" @click="utility('cache')">清理缓存</button
              ><button class="btn" @click="utility('backup')">加密备份</button>
              <button class="btn" @click="utility('backups')">查看备份</button>
              <button class="btn" @click="utility('diagnostics')">导出脱敏诊断</button>
              <button class="btn" @click="utility('reindex')">重建索引</button
              ><button class="btn" @click="utility('recoveries')">合并前的原稿</button>
              <button class="btn" v-if="cloud" @click="panel = 'diagrams'">逻辑图库</button>
            </section>
          </div>
        </template>
      </Account>
    </section>
    <div class="notes-board" v-show="view === 'notes'" :class="{ 'with-ai': assistant }">
      <aside>
        <header>
          <span class="brand">我的笔记</span
          ><button title="本机与同步" @click="go('settings', 'device')"><Setting /></button>
        </header>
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
        <select v-if="scope === 'pending'" class="queue-filter" v-model="kind" aria-label="待同步分类">
          <option value="">全部待同步与待核对</option>
          <option
            v-for="(label, code) in kinds"
            :key="code"
            v-show="!['confirmed', 'downloaded'].includes(code)"
            :value="code"
          >
            {{ label }}
          </option>
        </select>
        <div class="filters">
          <select v-model="folder">
            <option value="">所有目录</option>
            <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
          </select>
          <input v-model="tag" list="tag-options" placeholder="# 筛选标签" />
          <datalist id="tag-options">
            <option v-for="t in status.catalog?.tags" :key="t.id" :value="t.name" />
          </datalist>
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
          <button v-if="cloud && !multi" :disabled="busy || syncing" @click="panel = 'catalog'">
            分类管理
          </button>
          <button
            @click="
              multi = !multi;
              clearSelection()
            "
          >
            {{ multi ? '退出多选' : '批量整理' }}
          </button>
          <template v-if="multi">
            <button @click="selectPage">全选本页</button>
            <button @click="clearSelection">清空</button>
            <button
              v-if="cloud"
              :disabled="busy"
              @click="
                flush()
                  .then(() => (panel = 'diagrams'))
                  .catch(report)
              "
            >
              逻辑图
            </button>
            <small>已选 {{ selected.length }} 篇 · 翻页或筛选即清空</small>
            <button
              v-if="scope !== 'trash'"
              :disabled="!selected.length || busy"
              @click="prepareBatch('move')"
            >
              移动
            </button>
            <button
              v-if="scope !== 'trash'"
              :disabled="!selected.length || busy"
              @click="prepareBatch('trash')"
            >
              回收
            </button>
            <button :disabled="!selected.length || busy" @click="exportDocs('selected')">导出 ZIP</button>
          </template>
        </div>
        <div class="list">
          <button
            v-for="item in list"
            :key="item.id"
            class="card"
            :class="{ chosen: multi ? selected.some((n) => n.uid === item.uid) : note?.id === item.id }"
            :aria-pressed="multi ? selected.some((n) => n.uid === item.uid) : undefined"
            @click="multi ? selectRow(item) : open(item.id)"
          >
            <strong
              ><template v-if="multi">{{ selected.some((n) => n.uid === item.uid) ? '☑' : '☐' }}　</template
              >{{ item.title || '未命名笔记' }}</strong
            >
            <span>{{ item.summary || '还没有正文' }}</span>
            <small
              >{{ date(item.modified) }} <b v-if="item.top">置顶</b>
              {{ noteLabel(item.sync, status, !!networkError) }}</small
            >
          </button>
          <p v-if="!list.length" class="muted">这里暂时没有笔记</p>
        </div>
        <nav v-if="offset || more">
          <button :disabled="!offset" @click="page(-1)"><ArrowLeft /></button>第
          {{ offset / 50 + 1 }} 页<button :disabled="!more" @click="page(1)">
            <ArrowRight />
          </button>
        </nav>
      </aside>
      <article>
        <header>
          <button v-if="cloud" :class="status.online ? 'connected' : 'paused'" @click="toggle">
            <Connection />{{
              !status.online ? '已暂停' : status.expired ? '待验证' : networkError ? '连接中断' : '云端连接'
            }}
          </button>
          <button @click="sync(true)" :disabled="!status.online || syncing" title="立即核对全部笔记">
            <Refresh />{{ state }}
          </button>
          <div class="spacer"></div>
          <button
            class="ai-trigger"
            :aria-expanded="assistant"
            @mousedown.prevent
            @click="assistant ? (assistant = false) : activeCloud ? tools() : go('settings', 'ai')"
          >
            <MagicStick />AI 助手
          </button>
          <button @click="pick"><Upload />导入</button
          ><button @click="panel = 'export'"><Download />导出</button>
        </header>
        <div v-if="cloud" class="cloudbar">
          <template v-if="status.expired"
            >登录已过期，本机可继续写作 <button @click="panel = 'reauth'">重新验证</button></template
          >
          <template v-else-if="networkError"
            >{{ networkError }} <button @click="sync(true)">重试</button></template
          >
          <template v-else-if="syncing"
            >正在核对笔记 · 已下载 {{ status.downloaded }} / {{ status.total }} 篇</template
          >
          <template v-else-if="!status.writable"
            >{{ serviceLabel(status) }}
            <button
              v-if="status.protocol === 0 && note && !note.remote && !note.fields.deleted"
              :disabled="!status.online"
              @click="panel = 'copy'"
            >
              另存云端副本
            </button>
          </template>
          <template v-else>已下载 {{ status.downloaded }} 篇 · 双向同步已开放</template>
        </div>
        <template v-if="note">
          <div class="cloudbar" v-if="note.sync.kind === 'missing'">
            清单中未找到原件，本机稿已保留。请先到网页核对。
            <button @click="restoreCopy(note.fields)" :disabled="busy">另存为新笔记</button>
            <button @click="exportDocs('images')">导出 ZIP</button>
          </div>
          <div
            class="cloudbar"
            v-else-if="
              scope === 'pending' ||
              note.sync.copies ||
              ['invalid', 'asset', 'retry'].includes(note.sync.kind)
            "
          >
            <span
              >{{ kinds[note.sync.kind]
              }}{{ note.sync.copies ? ' · 副本（版本→云端编号）' + note.sync.copies : '' }}
              {{
                note.sync.kind === 'invalid'
                  ? ' · 请检查目录、类型和标签'
                  : note.sync.kind === 'asset'
                    ? ' · 图片校验或上传失败'
                    : ''
              }}</span
            >
            <button
              v-if="cloud && status.writable && !note.remote"
              :disabled="syncing || !status.online || status.expired"
              @click="sync(false, note.id)"
            >
              重试本篇
            </button>
            <button @click="exportDocs('images')">导出本篇 ZIP</button>
          </div>
          <div v-if="missingImages.length" class="cloudbar" :title="missingImages.join('\n')">
            {{ missingImages.length }} 张图片未缓存或归属待核对，已保留引用
            <button
              v-if="status.protocol === 1"
              :disabled="busy || syncing || !status.online || status.expired"
              @click="loadImages"
            >
              下载本篇图片
            </button>
          </div>
          <section
            class="heading"
            @compositionstart.capture="composingMeta = true"
            @compositionend.capture="composingMeta = false"
          >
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
              <input
                v-model="tags"
                list="tag-options"
                :disabled="locked"
                placeholder="标签，逗号分隔"
                @input="edit"
              />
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
              本机和{{ cloud ? '网页' : '另一个副本' }}有不同修改，点击对照处理
            </button>
          </section>
          <Editor
            :key="key"
            ref="editor"
            :locked="locked"
            :repo="repo"
            :content="note.fields.content"
            :class="
              'pattern-' +
              (['dot', 'grid', 'star', 'cloud', 'ruled'].includes(status.prefs.background || '')
                ? status.prefs.background
                : 'none')
            "
            :dark="!!status.prefs.dark"
            :online="activeCloud"
            :cloud-id="activeCloud && note.serverId ? note.serverId : undefined"
            :title="note.fields.title"
            :note-type="note.fields.noteType"
            :style="paperStyle"
            :blocked="!!panel || view !== 'notes'"
            :configured="configured"
            :draft-completion="draftCompletion"
            @action="tools"
            @accepted="accepted"
            @mouseup="assistant && tools()"
            @keyup.shift="assistant && tools()"
            @edited="edit"
            @error="report"
          />
          <footer>
            <span
              >本机版本 {{ note.rev }}　·　{{
                cloud
                  ? status.protocol === 0
                    ? note.serverId
                      ? '已关联云端'
                      : '仅本机'
                    : '云端版本 ' + note.cloud
                  : '仅本机'
              }}</span
            >
            <span v-if="note.fields.deleted">{{ note.base?.deleted ? '云端已回收' : '仅本机回收' }}</span>
            <button
              v-if="note.fields.deleted && cloud && status.writable && clean"
              :disabled="syncing || busy || !status.online || status.expired"
              @click="historyAction('erase')"
            >
              永久删除
            </button>
            <button
              v-if="cloud"
              :disabled="!note.serverId || !status.online || syncing || status.expired"
              @click="onlineAction('history')"
            >
              云端历史
            </button>
            <button @click="flush().catch(report)">保存　Ctrl + S</button>
          </footer>
        </template>
        <div v-else class="empty">
          <Notebook />
          <h2>选一篇笔记，继续写</h2>
          <button class="primary" @click="create">新建笔记</button>
        </div>
      </article>
      <Online
        v-if="assistant"
        :note-scope="noteScope"
        :key="anchor?.uid"
        :anchor="anchor"
        :cloud-id="(anchor && note?.serverId) || undefined"
        :action="quick"
        :instruction="instruction"
        :extension="extension"
        :type="account.profile?.noteTypes?.items.find((t) => t.id === note?.fields.noteType)"
        :pending="dirty || !clean"
        @models="go('settings', 'ai')"
        @close="assistant = false"
        @capture="tools()"
        @apply="
          (a, p) =>
            applyResult(a, p).then(() => {
              if (!error) assistant = false
            })
        "
      />
    </div>
    <div v-if="panel" class="overlay" @click.self="closePanel">
      <section class="modal" :class="{ widepanel: panel === 'diagrams' }" role="dialog">
        <button class="close" @click="closePanel">关闭</button>
        <template v-if="panel === 'batch'">
          <h2>{{ action === 'move' ? '移动' : '回收' }}本页选中的 {{ selected.length }} 篇笔记</h2>
          <select v-if="action === 'move'" v-model="batchFolder" aria-label="目标目录">
            <option v-for="f in folders" :key="f.id" :value="f.id">{{ f.name }}</option>
          </select>
          <p v-for="row in selected" :key="row.uid">{{ row.title || '未命名笔记' }} · #{{ row.id }}</p>
          <button @click="closePanel">取消</button>
          <button class="primary" :disabled="busy || !selected.length" @click="runBatch()">
            确认{{ action === 'move' ? '移动' : '回收' }}
          </button>
        </template>
        <template v-if="panel === 'results'">
          <h2>本机整理结果</h2>
          <p>完成 {{ results.filter((r) => !r.error).length }} / {{ results.length }} 篇</p>
          <p v-for="r in results" :key="r.uid">
            {{ r.title || '未命名笔记' }} · #{{ r.id }} · {{ r.error || '已完成' }}
            <button v-if="r.error" :disabled="busy" @click="runBatch(r)">单篇重试</button>
          </p>
        </template>
        <Catalog
          v-if="panel === 'catalog' || panel === 'typePlugins'"
          :initial-type="panel === 'typePlugins' ? note?.fields.noteType : undefined"
          :repo="repo"
          :status="status"
          :busy="busy"
          @error="report"
          @apply="catalogEdit"
          @filter="
            scope = 'all';
            folder = term = panel = '';
            tag = $event; go('notes')
          "
        />
        <Guide v-if="panel === 'guide'" :repo="repo" :replay="replay" @done="closePanel" />
        <Diagrams
          v-if="panel === 'diagrams'"
          :rows="selected"
          :repo="repo"
          :online="activeCloud"
          :dark="!!status.prefs.dark"
        />
        <template v-if="panel === 'inventory'">
          <h2>核对本账号的旧稿</h2>
          <p>
            开启后会自动提交旧稿和后续更改，包括移入回收站。已有的副本独立保留，待核对的原件不会自动重建。可先取消并导出待同步
            ZIP。
          </p>
          <p v-if="!inventory.length">没有旧稿或副本记录。</p>
          <p v-for="item in inventory" :key="item.uid">
            {{ item.title || '未命名笔记' }} · 本机 #{{ item.id }} · 版本 {{ item.rev }} ·
            {{ kinds[item.kind] }} <br v-if="item.copies" /><small v-if="item.copies"
              >副本（版本→云端编号）{{ item.copies }}</small
            >
          </p>
          <button @click="closePanel">取消</button>
          <button :disabled="busy || syncing" class="primary" @click="confirmUpload">
            已核对，允许自动上传
          </button>
        </template>
        <template v-if="panel === 'reauth'"
          ><h2>验证当前账号</h2>
          <p>请使用原账号登录以恢复同步。切换账号请先退出。</p>
          <SignIn :busy="busy" @submit="verify" />
        </template>
        <template v-if="panel === 'copy'">
          <h2>另存云端副本</h2>
          <p>
            以「副本 ·
            {{
              note?.fields.title
            }}」新建一篇云端笔记，发送标题、正文、目录、标签和类型。原文不变，本机待同步稿仍将保留。旧服务会按今天的新建记录统计字数。含本机图片的文稿请先导出
            ZIP。
          </p>
          <button @click="closePanel">取消</button>
          <button class="primary" :disabled="busy || syncing" @click="onlineAction('copy')">
            确认创建副本
          </button>
        </template>
        <template v-if="panel === 'history'">
          <h2>云端历史</h2>
          <p v-if="!history.length">暂无历史快照</p>
          <p v-if="status.protocol !== 1">当前服务只提供历史清单。</p>
          <p v-for="h in history" :key="h.id">
            {{ h.createTime }} · {{ h.title }} · {{ h.wordCount }} 字 · {{ h.source }}
            <button
              v-if="status.protocol === 1"
              :disabled="busy"
              @click="historyAction('historyPreview', h.id)"
            >
              查看
            </button>
          </p>
          <section v-if="historyPreview && note">
            <h3>{{ historyPreview.title }}</h3>
            <details open>
              <summary>历史正文</summary>
              <pre>{{ historyPreview.content }}</pre>
            </details>
            <details>
              <summary>对照当前稿（− 当前　＋ 历史）</summary>
              <pre
                v-if="historyDiff"
              ><span v-for="(part,i) in historyDiff" :key="i" :class="{added:part.added,removed:part.removed}">{{(part.added?'＋ ':part.removed?'− ':'')+part.value}}</span></pre>
              <pre v-else>{{ note.fields.content }}</pre>
            </details>
            <button
              :disabled="busy"
              @click="
                restoreCopy({ ...note.fields, title: historyPreview.title, content: historyPreview.content })
              "
            >
              另存为新笔记
            </button>
            <button
              :disabled="busy || !clean || !status.writable || note.fields.deleted"
              @click="historyAction('restoreHistory', historyPreview.id)"
            >
              恢复此版本
            </button>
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
          <button v-if="!cloud || status.writable" class="primary" :disabled="syncing" @click="logout(true)">
            先同步再退出
          </button>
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
                {{ cloud ? '用网页端' : '用另一份' }}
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
