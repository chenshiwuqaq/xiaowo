<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { ElDialog, ElMessage, ElMessageBox } from 'element-plus'
import { diffChars } from 'diff'
import { aiApi } from '@/api'
import { getCode } from '@/api/http'
import type { NoteChoice, NoteScope, NoteSource, NoteTurn, PreparedNote, RewritePreview } from '@/api/types'
import { renderMarkdown } from '@/utils/markdown'

const props = defineProps<{ scope: NoteScope; reviewing: boolean }>()
defineEmits<{ close: [] }>()
const query = ref('')
const searchBox = ref<HTMLInputElement>()
const expanded = ref(true)
const matches = ref<NoteChoice[]>([])
const selected = ref<NoteChoice[]>([])
const more = ref(false)
const searching = ref(false)
const searchError = ref('')
let timer: ReturnType<typeof setTimeout>
let sequence = 0

async function search(append = false) {
  const ticket = ++sequence
  searching.value = true
  searchError.value = ''
  try {
    const rows = await props.scope.search(query.value.trim(), append ? matches.value.length : 0)
    if (ticket !== sequence) return
    matches.value = [...(append ? matches.value : []), ...rows.slice(0, 50)]
    more.value = rows.length > 50
  } catch (e) {
    if (ticket === sequence) searchError.value = reason(e)
  } finally {
    if (ticket === sequence) searching.value = false
  }
}
watch(query, () => {
  sequence++
  clearTimeout(timer)
  matches.value = []
  more.value = false
  searching.value = true
  timer = setTimeout(() => void search(), 250)
})
onMounted(() => {
  void search()
  searchBox.value?.focus()
})

type Review = { note: PreparedNote; preview?: RewritePreview; error?: string; state?: '已写回' | '已跳过' }
const action = ref<'chat' | 'polish'>('chat')
const question = ref('')
const instruction = ref('')
const history = ref<NoteTurn[]>([])
const reviews = ref<Review[]>([])
const current = ref<Review>()
const dialog = ref(false)
const progress = ref('')
const issue = ref('')
const writing = ref(false)
const controller = shallowRef<AbortController>()
const busy = computed(() => !!controller.value || writing.value || props.reviewing)
const changes = computed(() => {
  const p = current.value?.preview
  return p && diffChars(p.original, p.revised, { timeout: 150, maxEditLength: 2000 })
})
const chosen = (n: NoteChoice) => selected.value.some(s => s.uid === n.uid)
const label = (n: NoteChoice) => n.title || '无标题笔记'
function reason(e: unknown) {
  if (getCode(e) === 2001) return '请先在设置里配置 AI 模型'
  if (getCode(e) === 2002 && String(e).includes('（2002）')) return '模型未完成处理，请检查模型配置和输出上限'
  return e instanceof Error ? e.message : String(e)
}
const source = (n: PreparedNote): NoteSource => n.content === undefined
  ? { id: n.id, revision: n.revision }
  : { title: label(n), content: n.content }

function toggle(n?: NoteChoice) {
  if (busy.value) return
  if (!n) selected.value = []
  else if (chosen(n)) selected.value = selected.value.filter(s => s.uid !== n.uid)
  else if (selected.value.length >= 50) return ElMessage.warning('一次最多选择 50 篇')
  else selected.value.push(n)
  history.value = []
  reviews.value = []
  issue.value = ''
  if (!selected.value.length) expanded.value = true
}

function stop() {
  controller.value?.abort()
  controller.value = undefined
  progress.value = ''
}
let confirming = false
onBeforeUnmount(() => {
  sequence++
  clearTimeout(timer)
  stop()
  if (confirming) ElMessageBox.close()
})

async function run() {
  const mode = action.value
  const prompt = (mode === 'chat' ? question.value : instruction.value).trim()
  if (busy.value || !selected.value.length || (mode === 'chat' && !prompt)) return
  const task = new AbortController()
  controller.value = task
  issue.value = ''
  progress.value = '正在核对笔记…'
  try {
    const notes = await props.scope.prepare(selected.value)
    if (task.signal.aborted) return
    const changed = notes.some((n, i) => n.revision !== selected.value[i]?.revision)
    selected.value = notes.map(({ content, ...brief }) => brief)
    if (changed) history.value = []
    const turns = history.value.slice(-4)
    if (mode === 'chat' && turns.some(turn => turn.answer.length > 16000))
      throw Error('上一轮回答过长，请点击「新对话」后提问')
    if (notes.some(n => n.content !== undefined)) {
      if (mode === 'chat' && notes.some(n => !n.content?.trim())) throw Error('所选笔记包含空正文，请移除后重试')
      if (mode === 'chat' && notes.reduce((sum, n) => sum + (n.content?.length || 0), 0) > 60000)
        throw Error('所选正文超过 6 万字符，请减少篇数')
      const list = notes.map((n, i) => '[' + (i + 1) + '] ' + label(n) + ' · ' + n.content?.length + ' 字符')
      const info = mode === 'chat' ? '综合提问，附带本次最近 ' + turns.length + ' 轮问答' : '逐篇润色，每篇单独请求'
      confirming = true
      try {
        await ElMessageBox.confirm(
          '将以下本机笔记的标题和全文发送给模型服务，包含尚未同步的修改，可能产生费用。\n' +
          list.join('\n') + '\n\n' + info + (prompt ? '\n' + prompt : ''),
          '确认发送 ' + notes.length + ' 篇笔记？',
          { confirmButtonText: '确认发送', cancelButtonText: '取消', customClass: 'notes-scope-confirm' },
        )
      } catch { return } finally { confirming = false }
    }
    if (task.signal.aborted) return
    expanded.value = false
    if (mode === 'chat') {
      progress.value = '正在阅读 ' + notes.length + ' 篇笔记…'
      const result = await aiApi.notes({ action: mode, sources: notes.map(source), instruction: prompt, history: turns }, task.signal)
      if (task.signal.aborted) return
      history.value.push({ question: prompt, answer: result.revised })
      question.value = ''
      await nextTick()
      answers.value?.lastElementChild?.scrollIntoView({ block: 'nearest' })
    } else {
      reviews.value = []
      for (const n of notes) {
        if (task.signal.aborted) break
        progress.value = '正在润色 ' + (reviews.value.length + 1) + ' / ' + notes.length
        try {
          if (n.content !== undefined && !n.content.trim()) throw Error('这篇笔记没有正文')
          const preview = await aiApi.notes({ action: mode, sources: [source(n)], instruction: prompt, history: [] }, task.signal)
          if (!task.signal.aborted) reviews.value.push({ note: n, preview })
        } catch (e) {
          if (!task.signal.aborted) reviews.value.push({ note: n, error: reason(e) })
        }
      }
    }
  } catch (e) {
    if (!task.signal.aborted) issue.value = reason(e)
  } finally {
    if (controller.value === task) stop()
  }
}

const answers = ref<HTMLElement>()
function inspect(row: Review) {
  current.value = row
  dialog.value = true
}
async function apply() {
  const row = current.value
  if (!row?.preview || row.state || busy.value) return
  writing.value = true
  try {
    const revision = await props.scope.apply(row.note, row.preview)
    row.state = '已写回'
    const item = selected.value.find(s => s.uid === row.note.uid)
    if (item) item.revision = revision
    history.value = []
    dialog.value = false
    void search()
    ElMessage.success('已写回《' + label(row.note) + '》')
  } catch (e) {
    ElMessage.error(reason(e))
  } finally {
    writing.value = false
  }
}
</script>

<template>
  <section class="scope">
    <header>
      <button type="button" class="mini" :disabled="writing" @click="$emit('close')">‹ 返回单篇</button>
      <button type="button" class="mini" :aria-expanded="expanded" @click="expanded = !expanded">
        {{ expanded ? '收起搜索' : '搜索添加' }} · 已选 {{ selected.length }} 篇
      </button>
    </header>
    <div v-if="expanded" class="picker">
      <input v-model="query" ref="searchBox" class="field" type="search" placeholder="搜索笔记标题或正文" aria-label="搜索笔记标题或正文" />
      <div class="matches">
        <label v-for="n in matches" :key="n.uid" :title="n.summary || label(n)">
          <input type="checkbox" :checked="chosen(n)" :disabled="busy" @change="toggle(n)" />
          <span>{{ label(n) }}</span>
        </label>
        <small v-if="searching">搜索中…</small>
        <small v-else-if="searchError">{{ searchError }}</small>
        <small v-else-if="!matches.length">没有找到笔记</small>
        <button v-else-if="more" class="mini" @click="search(true)">加载更多</button>
      </div>
    </div>
    <div v-if="selected.length" class="chips">
      <button v-for="(n, i) in selected" :key="n.uid" type="button" class="chip" :disabled="busy"
        :title="'移除《' + label(n) + '》'" @click="toggle(n)">[{{ i + 1 }}] {{ label(n) }} ×</button>
      <button class="mini" :disabled="busy" @click="toggle()">清空</button>
    </div>
    <small class="muted">仅使用勾选的笔记全文。更改选择或退出多篇模式会清空问答和预览。</small>
    <nav>
      <button v-for="m in (['chat', 'polish'] as const)" :key="m" type="button" class="btn btn--sm"
        :aria-pressed="action === m" :disabled="busy" @click="action = m; issue = ''">
        {{ m === 'chat' ? '综合提问' : '逐篇润色' }}
      </button>
    </nav>
    <template v-if="action === 'chat'">
      <div v-if="history.length" ref="answers" class="answers">
        <article v-for="(turn, i) in history" :key="i">
          <strong>{{ turn.question }}</strong>
          <div v-html="renderMarkdown(turn.answer)"></div>
        </article>
      </div>
      <button v-if="history.length" class="mini" :disabled="busy" @click="history = []">新对话</button>
      <textarea v-model="question" class="field" :disabled="busy" rows="2" maxlength="2000"
        placeholder="提问，例如这些笔记有哪些共同观点？" @keydown.ctrl.enter.prevent="run" />
    </template>
    <template v-else>
      <textarea v-model="instruction" class="field" :disabled="busy" rows="2" maxlength="2000"
        placeholder="润色要求（可选），例如保留口语感" />
      <small class="muted">每篇单独生成，确认后才写回。重新生成会替换已有预览。</small>
    </template>
    <p v-if="issue" role="alert">{{ issue }}</p>
    <footer>
      <template v-if="controller">
        <small role="status">{{ progress }}</small>
        <button class="btn btn--sm" @click="stop">停止</button>
      </template>
      <button v-else class="btn btn--sm btn--primary"
        :disabled="busy || !selected.length || (action === 'chat' && !question.trim())" @click="run">
        {{ action === 'chat' ? '发送问题' : '生成润色预览' }}
      </button>
    </footer>
    <template v-if="action === 'polish'">
      <div v-for="(row, i) in reviews" :key="row.note.uid" class="review-row">
        <span>[{{ i + 1 }}] {{ label(row.note) }}</span>
        <small v-if="row.error" role="alert">{{ row.error }}</small>
        <small v-else-if="row.state">{{ row.state }}</small>
        <small v-else-if="row.preview?.original === row.preview?.revised">无改动</small>
        <button v-else type="button" class="btn btn--sm" @click="inspect(row)">查看差异</button>
      </div>
    </template>
    <ElDialog v-model="dialog" append-to-body width="min(720px, 92vw)" top="8vh"
      :title="current ? '润色预览 · ' + label(current.note) : ''" :show-close="!writing"
      :close-on-click-modal="false" :close-on-press-escape="!writing">
      <template v-if="current?.preview">
        <div class="diff">
          <pre v-if="changes"><span v-for="(c, i) in changes" :key="i" :class="{ removed: c.removed, added: c.added }">{{ c.value }}</span></pre>
          <template v-else>
            <strong>原文</strong><pre>{{ current.preview.original }}</pre>
            <strong>润色后</strong><pre>{{ current.preview.revised }}</pre>
          </template>
        </div>
      </template>
      <template #footer>
        <button v-if="current" class="btn btn--sm" :disabled="writing" @click="current.state = '已跳过'; dialog = false">跳过此篇</button>
        <button class="btn btn--primary btn--sm" :disabled="busy" @click="apply">确认写回此篇</button>
      </template>
    </ElDialog>
  </section>
</template>

<style scoped>
.scope { display: flex; flex-direction: column; gap: 10px; padding: 12px; min-height: 0; overflow-y: auto; font-size: 13px; overflow-wrap: anywhere; }
.scope > * { flex: none; }
.mini { color: var(--brand-text); border: 0; background: none; padding: 3px 0; font-size: 12px; cursor: pointer; }
.mini:hover { text-decoration: underline; }
.mini:disabled { opacity: .5; cursor: default; }
.scope textarea.field { min-height: 64px; font-size: 13px; }
.scope nav, .scope header, .scope footer { min-height: 0; padding: 0; background: transparent; border: 0; }
header, footer, nav, .chips, .review-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
header, .review-row { justify-content: space-between; }
footer { justify-content: flex-end; }
nav button { flex: 1; }
nav button[aria-pressed=true] { background: var(--brand-soft); color: var(--brand-text); border-color: var(--brand-base); }
.picker { padding: 8px; background: var(--paper-muted); border-radius: var(--r-md); }
.matches { max-height: 19vh; margin-top: 6px; overflow-y: auto; }
.matches label { display: flex; gap: 8px; padding: 5px; cursor: pointer; align-items: center; }
.matches label:hover { background: var(--brand-soft); }
.matches input { accent-color: var(--brand-base); }
.matches span, .chip { display: block; max-width: 100%; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.chips { max-height: 12vh; overflow-y: auto; }
.chip { cursor: pointer; }
small { font-size: 12px; line-height: 1.55; }
article, .review-row { border-top: 1px solid var(--paper-line); padding: 8px 0; line-height: 1.6; }
article strong { color: var(--brand-text); }
article :deep(pre), .diff pre { white-space: pre-wrap; overflow-wrap: anywhere; user-select: text; font: inherit; }
.diff { max-height: 57vh; overflow-y: auto; line-height: 1.85; }
.removed { text-decoration: line-through; background: #d55b5140; }
.added { background: #36ac6540; }
[role=alert] { color: var(--danger); }
:global(.notes-scope-confirm .el-message-box__message) { max-height: 50vh; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
