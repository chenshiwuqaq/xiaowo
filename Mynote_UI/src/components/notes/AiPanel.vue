<script setup lang="ts">
import AppSelect from '@/components/common/AppSelect.vue'
/**
 * AI 助手面板，绑定在笔记书页右侧。
 *
 * 能力分三类：
 * 1. 对话（SSE 流式）：自由问答，可延续会话、回看历史；
 * 2. 改写（预览 + 确认覆盖）：润色 / 扩写 / 缩写，选中文字后先出 diff，用户确认才覆盖；
 * 3. 场景化（无需 Key 也能用）：科研 → 参考文献推荐；生活 / 小说 → 背景知识浮现；
 *    另有续写、拟题、摘要、一致性检查等快捷动作，结果可直接插入正文。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import ExtensionArguments from './ExtensionArguments.vue'
import AiNoteSelection from './AiNoteSelection.vue'
import AiNoteRewrites from './AiNoteRewrites.vue'
import { source } from './noteSources'
import WorkflowPicker from './WorkflowPicker.vue'
import PluginEntries from './PluginEntries.vue'
import { runPlugin } from './pluginRun'
import { operations } from '@/api/composition'
import { aiApi, aiToolApi } from '@/api'
import { getCode, streamChat } from '@/api/http'
import type {
  AgentAnswer,
  AiMessage,
  AiSession,
  AiTool,
  NoteType,
  NoteScope,
  NoteChoice,
  NoteSource,
  NoteTurn,
  AiToolRunResult,
  AiToolTextData,
  KnowledgeResult,
  ReferenceItem,
  ReferenceResult,
  RewritePreview,
  Suggestions,
} from '@/api/types'
import { ElMessage, ElMessageBox } from 'element-plus'
import { renderMarkdown } from '@/utils/markdown'

const workflowPicker=ref<InstanceType<typeof WorkflowPicker>>()
const props = defineProps<{
  noteScope: NoteScope
  noteId: number | null
  draftAction?: (label: string, instruction?: string) => Promise<string>
  pendingSave: boolean
  quickOpen: boolean
  reviewing: boolean
  testingExtension?: number
  noteType?: NoteType
  selection: string
  configured: boolean
  model?: string | null
  providerName?: string | null
}>()

const emit = defineEmits<{
  insert: [text: string, pluginResult?: boolean]
  rewrite: [preview: RewritePreview, action: 'polish' | 'expand' | 'shrink']
  'rewrite-start': []
  'rewrite-end': []
  openSettings: []
}>()

interface ChatMsg {
  role: 'user' | 'assistant'
  content: string
}

// ---------- 对话 ----------
const messages = ref<ChatMsg[]>([])
const input = ref('')
const inputRef = ref<HTMLTextAreaElement | null>(null)
const chatList = ref<HTMLElement>()
const streaming = ref(false)
let controller: AbortController | undefined
const retryQuestion = ref('')
function stopChat(){
  controller?.abort()
  controller=undefined
  streaming.value=false
}
onBeforeUnmount(stopChat)
const sessionId = ref<number | null>(null)
const sessions = ref<AiSession[]>([])

// ---------- 插件（动态工具） ----------
const tools = ref<AiTool[]>([])
const toolResults = ref<Record<string, AiToolRunResult>>({})
const busyTool = ref<string | null>(null)
const bindingRefId = ref<number | null>(null)

// ---------- 各类结果 ----------
const suggestions = ref<Suggestions | null>(null)
const actionText = ref<{ action: string; text: string; model?: string } | null>(null)

// ---------- 忙状态 ----------
const busyRewrite = ref(false)
const busyAction = ref<string | null>(null)

// ---------- 侧边栏导航 ----------
type TabKey = 'tools' | 'plugins' | 'chat'
const activeTab = ref<TabKey>(props.testingExtension ? 'plugins' : 'tools')
const picker = ref<InstanceType<typeof AiNoteSelection>>()
const batchRewrite = ref<InstanceType<typeof AiNoteRewrites>>()
const chosen = ref<NoteChoice[]>([])
const scoped = computed(() => chosen.value.length > 0)
const scopeKey = computed(() => chosen.value.map(n => n.uid).join('/'))
const scopeBusy = ref(false)
const scopedRunning = computed(() => scoped.value && (scopeBusy.value || streaming.value || !!busyAction.value || !!busyTool.value))
const pluginBusy = computed(() => !!busyTool.value || scopedRunning.value)
watch(activeTab, () => picker.value?.collapse())
const turns = ref<NoteTurn[]>([])
let agentSources: NoteSource[] | undefined
const extension = (tool: AiTool) => tool.id.startsWith('ext:')
const testing = (tool: AiTool) => tool.id.startsWith('ext:' + props.testingExtension + ':')
const showAllPlugins = ref(false)
const selectedForType = (tool: AiTool) => props.noteType?.plugins.includes(tool.id)
  || (props.noteType?.allExtensions && extension(tool))
const visibleTools = computed(() => tools.value
  .filter(t => selectedForType(t) || testing(t) || showAllPlugins.value)
  .sort((a, b) => Number(testing(b)) - Number(testing(a))))
const toolsError = ref('')
let generation = 0
let confirming = false
function invalidateResults() {
  generation++
  agentSources = undefined
  if (busyRewrite.value) emit('rewrite-end')
  busyRewrite.value = false
  busyAction.value = null
  resumeTicket.value = ''
  if (confirming) ElMessageBox.close()
  answer.value = undefined
}
onBeforeUnmount(invalidateResults)

function applied(uid: string, revision: string) {
  const item = chosen.value.find(n => n.uid === uid)
  if (item) item.revision = revision
  newChat()
  toolResults.value = {}
  actionText.value = null
  invalidateResults()
}

async function prepare(label = '', rewrite = false) {
  const ticket = generation
  picker.value?.collapse()
  const docs = await props.noteScope.prepare(chosen.value, rewrite)
  if (ticket !== generation) throw Error('已切换笔记，操作取消')
  if (docs.some((n, i) => n.revision !== chosen.value[i]?.revision)) {
    turns.value = []
    messages.value = []
    toolResults.value = {}
    actionText.value = null
    answer.value = undefined
    resumeTicket.value = ''
  }
  chosen.value = docs.map(({ content, ...item }) => item)
  // 插件和委托助手沿用桌面端桥接层的发送确认。
  if (label && docs.some(n => n.content !== undefined)) {
    const list = docs.map((n, i) => '[' + (i + 1) + '] ' + (n.title || '无标题笔记') + ' · ' + n.content?.length + ' 字符')
    confirming = true
    try {
      await ElMessageBox.confirm(
        '将以下本机稿的标题和正文发送给模型服务，包含未同步的修改，可能产生费用。\n' +
          list.join('\n') + '\n\n' + label,
        '确认发送 ' + docs.length + ' 篇笔记？',
        { confirmButtonText: '确认发送', cancelButtonText: '取消', customClass: 'plugin-preview notes-scope-confirm' },
      )
    } finally { confirming = false }
  }
  if (ticket !== generation) throw Error('已切换笔记，操作取消')
  return docs
}

function modelLabel(): string {
  if (props.model) return '默认 · ' + (props.providerName ? `${props.providerName} · ${props.model}` : props.model)
  return '未配置模型'
}

function explain(error: unknown): string {
  const code = getCode(error)
  const raw = error instanceof Error && error.message ? error.message : ''
  if (code === 2001) return '还没有配置 AI 模型，请到「个人设置 - AI 模型」里填写 API Key'
  if (code === 2002) return raw || 'AI 服务暂时不可用，稍后再试'
  return raw || '操作没有成功'
}

// ---------- 会话 ----------
async function loadSessions() {
  if (props.noteId == null && !props.draftAction) {
    sessions.value = []
    return
  }
  try {
    const list = await aiApi.sessions(props.noteId ?? undefined)
    sessions.value = props.noteId == null ? list.filter(item => !item.noteId) : list
  } catch {
    sessions.value = []
  }
}

async function pickSession(value: string) {
  if (!value) {
    newChat()
    return
  }
  const sid = Number(value)
  if (!Number.isFinite(sid)) return
  stopChat()
  retryQuestion.value=''
  messages.value=[]
  sessionId.value = sid
  try {
    const list = await aiApi.messages(sid)
    if(sessionId.value!==sid||messages.value.length)return
    messages.value = list
      .filter((m: AiMessage) => m.role === 'user' || m.role === 'assistant')
      .map((m: AiMessage) => ({ role: m.role as 'user' | 'assistant', content: m.content }))
  } catch (error) {
    ElMessage.error(explain(error))
  }
}

function newChat() {
  stopChat()
  turns.value = []
  retryQuestion.value=''
  sessionId.value = null
  messages.value = []
}

// ---------- 对话发送 ----------
async function send() {
  const question = input.value.trim()
  if (!question || streaming.value || scopedRunning.value) return
  if (scoped.value) {
    if (question.length > 2000) return ElMessage.warning('单条提问不要超过 2000 字')
    const task = controller = new AbortController()
    streaming.value = true
    try {
      const docs = await prepare('综合提问，将附带最近至多四轮问答。\n' + question)
      if (task.signal.aborted) return
      const history = turns.value.slice(-4)
      if (history.some(t => t.answer.length > 16000)) throw Error('历史回答过长，请新建对话')
      const result = await aiApi.notes({ action: 'chat', sources: docs.map(source), instruction: question, history }, task.signal)
      if (task.signal.aborted) return
      if (result.explanation) ElMessage.info(result.explanation)
      messages.value.push({ role: 'user', content: question }, { role: 'assistant', content: result.revised })
      turns.value.push({ question, answer: result.revised })
      input.value = ''
      await nextTick()
      chatList.value?.lastElementChild?.scrollIntoView({ block: 'nearest' })
    } catch (error) {
      if (!task.signal.aborted && error instanceof Error) ElMessage.error(explain(error))
    } finally {
      if (controller === task) stopChat()
    }
    return
  }
  if (props.noteId == null && !props.draftAction) {
    ElMessage.warning('先打开一篇笔记，再来和助手聊')
    return
  }
  input.value = ''
  messages.value.push({ role: 'user', content: question })
  messages.value.push({ role:'assistant',content:'' })
  const assistant=messages.value[messages.value.length-1]!
  const task=controller=new AbortController()
  retryQuestion.value=question
  streaming.value = true
  try {
    const result = await streamChat(
      { noteId: props.noteId ?? undefined, sessionId: sessionId.value, question },
      (delta: string) => {
        if(!task.signal.aborted) assistant.content += delta
      },task.signal,
    )
    if(task.signal.aborted)return
    retryQuestion.value=''
    if (result.sessionId) sessionId.value = result.sessionId
    await loadSessions()
  } catch (error) {
    if(!task.signal.aborted)assistant.content = assistant.content || explain(error)
  } finally {
    if(controller===task)stopChat()
  }
}

// ---------- 改写（润色/扩写/缩写） ----------
async function doRewrite(action: 'polish' | 'expand' | 'shrink') {
  if (scoped.value) return batchRewrite.value?.run(action)
  if (props.noteId == null && !props.draftAction) {
    ElMessage.warning('先打开一篇笔记')
    return
  }
  if (!props.selection.trim()) {
    ElMessage.warning('先在编辑器里选中要修改的文字，再点润色 / 扩写 / 缩写')
    return
  }
  if (busyRewrite.value || props.reviewing) return
  const revision = generation
  busyRewrite.value = true
  emit('rewrite-start')
  try {
    const preview = props.noteId == null
      ? { original: props.selection, revised: await props.draftAction!({ polish: '润色', expand: '扩写', shrink: '缩写' }[action]) }
      : await aiApi.rewrite({ noteId: props.noteId, action, selection: props.selection })
    // 改写建议交给书写页在编辑器里内联展示，而不是堆在面板里
    if (revision === generation) emit('rewrite', preview, action)
  } catch (error) {
    if (revision === generation) ElMessage.error(explain(error))
  } finally {
    if (revision === generation) {
      busyRewrite.value = false
      emit('rewrite-end')
    }
  }
}

// ---------- 快捷动作 ----------
const ACTION_LABELS: Record<string, string> = {
  continue: '续写',
  title: '拟题',
  summary: '摘要',
  consistency: '一致性',
  name: '起名',
  ending: '写结尾',
}

async function doAction(action: string, instruction?: string) {
  if (props.noteId == null && !props.draftAction) {
    ElMessage.warning('先打开一篇笔记')
    return
  }
  if (busyAction.value || scopedRunning.value) return
  const revision = generation
  actionText.value = null
  busyAction.value = action
  try {
    if (scoped.value) {
      const docs = await prepare((ACTION_LABELS[action] || action) + ' · 使用勾选的笔记')
      const response = await aiApi.notes({ action, sources: docs.map(source), instruction: instruction || '', history: [] }, new AbortController().signal)
      if (revision !== generation) return
      if (response.explanation) ElMessage.info(response.explanation)
      actionText.value = { action, text: response.revised, model: response.model }
      return
    }
    const result = props.noteId == null
      ? { text: await props.draftAction!(ACTION_LABELS[action] || action, instruction), model: undefined }
      : await aiApi.action({
      noteId: props.noteId,
      action,
      instruction,
      selection: instruction ? undefined : props.selection || undefined,
      sessionId: sessionId.value ?? undefined,
    })
    if (revision === generation) actionText.value = { action, text: result.text, model: result.model }
  } catch (error) {
    if (revision === generation && error instanceof Error) ElMessage.error(explain(error))
  } finally {
    if (revision === generation) busyAction.value = null
  }
}

function insertAction() {
  if (!actionText.value) return
  emit('insert', actionText.value.text, true)
  actionText.value = null
}

// ---------- 插件（动态工具） ----------
async function loadTools() {
  try {
    toolsError.value = ''
    tools.value = await aiToolApi.list()
  } catch (error) {
    toolsError.value = explain(error)
    tools.value = []
  }
}

// 临时浏览全部工具不扩大委托助手的调用范围。
const agentTools = computed(() => tools.value.filter(t => t.agentCallable && selectedForType(t)))
const selectedTools = ref<string[]>([])
watch(agentTools, available => {
  selectedTools.value = available.slice(0, 40).map(tool => tool.id)
}, { immediate: true })
const goal = ref('')
const answer = ref<AgentAnswer>()
const resumeTicket = ref('')

async function resumeAgent() {
  const noteId = scoped.value ? undefined : props.noteId ?? undefined
  if ((!scoped.value && (!noteId || props.pendingSave)) || pluginBusy.value || !resumeTicket.value) return
  const current = generation
  busyTool.value = 'agent'
  try {
    const result = await aiToolApi.resume({ noteId, ticket: resumeTicket.value, tools: [...selectedTools.value] })
    if (generation === current) answer.value = result
  } catch (error) {
    ElMessage.error(explain(error))
  } finally {
    if (generation === current) resumeTicket.value = ''
    busyTool.value = null
  }
}
const pendingTool = computed(() => agentTools.value.find(tool =>
  tool.id === answer.value?.pending?.toolId && tool.outbound && selectedTools.value.includes(tool.id)))
watch(scopeKey, () => {
  newChat()
  toolResults.value = {}
  inputMemory = {}
  actionText.value = null
  invalidateResults()
})
watch(() => [props.noteId, props.noteType?.id, props.noteType?.plugins.join('|')].join('/'), () => {
  goal.value = ''
  showAllPlugins.value = false
  inputMemory = {}
  toolResults.value = {}
  invalidateResults()
})

function previewSuggestion() {
  const pending = answer.value?.pending
  if (pending && pendingTool.value) void runTool(pendingTool.value, pending.args, true)
}

async function runAgent() {
  const noteId = scoped.value ? undefined : props.noteId ?? undefined
  if ((!scoped.value && !noteId) || pluginBusy.value || !goal.value.trim()) return
  if (!scoped.value && props.pendingSave) return ElMessage.warning('请先保存笔记')
  const ticket = generation
  busyTool.value = 'agent'
  answer.value = undefined
  resumeTicket.value = ''
  try {
    agentSources = scoped.value ? (await prepare()).map(source) : undefined
    const result = await aiToolApi.agent({ noteId, goal: goal.value, sources: agentSources,
      selection: scoped.value ? undefined : props.selection || undefined,
      tools: [...selectedTools.value] })
    if (ticket === generation) answer.value = result
  } catch (error) {
    ElMessage.error(explain(error))
  } finally {
    busyTool.value = null
  }
}

let inputMemory:Record<string,Record<string,unknown>>={}
const trialStep=ref<Record<string,string>>({})
function trialOptions(tool: AiTool) {
  const steps = tool.spec?.steps ?? []
  return [
    { value: '', label: '运行完整工作流' },
    ...steps.map((step, i) => ({
      value: step.stepId,
      label: '运行到第 ' + (i + 1) + ' 步 · ' + (step.label || step.target?.name || operations[step.op]),
    })),
  ]
}
function setTrialStep(id: string, value: string | number) {
  if (value === '') delete trialStep.value[id]
  else trialStep.value[id] = String(value)
}
async function copyResult(tool:AiTool,value?:string){
  try{await navigator.clipboard.writeText(value??textResult(tool)?.text??'');ElMessage.success('已复制')}
  catch{ElMessage.error('复制失败，请选择结果手动复制')}
}
async function runTool(tool: AiTool, args?: Record<string, unknown>, suggested = false, contextField?: string) {
  if (!scoped.value && props.noteId == null) {
    ElMessage.warning('先打开一篇笔记')
    return
  }
  if (pluginBusy.value) return
  if (!scoped.value && props.pendingSave) return ElMessage.warning('请先保存笔记')
  const noteId = scoped.value ? undefined : props.noteId ?? undefined
  const selection = scoped.value ? undefined : props.selection || undefined
  const ticket = generation
  busyTool.value = tool.id
  try {
    const continuation = suggested ? answer.value?.pending?.ticket : undefined
    const sources = !scoped.value ? undefined : suggested ? agentSources : (await prepare()).map(source)
    if (scoped.value && !sources) throw Error('所选笔记已变化，请重新发起任务')
    const valid=()=>ticket===generation && (scoped.value ||
      (props.noteId===noteId && !props.pendingSave && (props.selection||undefined)===selection))
    confirming=true
    const result=await runPlugin(tool,noteId,selection,args,continuation,trialStep.value[tool.id],valid,
      inputMemory[tool.id]??={},partial=>{toolResults.value[partial.toolId]=partial},sources,contextField,workflowPicker.value?.choose)
    if(!result||!valid())return
    toolResults.value = { ...toolResults.value, [tool.id]: result }
    if (suggested && answer.value) {
      answer.value.steps.push(tool.id)
      resumeTicket.value = continuation ?? ''
      answer.value.text = '已完成调用。可将结果交给模型继续原任务，或直接使用下方工具结果。'
      delete answer.value.pending
      await nextTick()
      document.getElementById('ai-tool-' + tool.id)?.scrollIntoView({ block: 'nearest' })
    }
  } catch (error) {
    ElMessage.error(explain(error))
  } finally {
    confirming=false
    busyTool.value = null
  }
}

function clearToolResult(id: string) {
  const next = { ...toolResults.value }
  delete next[id]
  toolResults.value = next
}

function textResult(tool: AiTool): AiToolTextData | null {
  const r = toolResults.value[tool.id]
  return r && r.renderType === 'text' ? (r.data as AiToolTextData) : null
}

function cardsResult(tool: AiTool): KnowledgeResult | null {
  const r = toolResults.value[tool.id]
  return r && r.renderType === 'cards' ? (r.data as KnowledgeResult) : null
}

function refsResult(tool: AiTool): ReferenceResult | null {
  const r = toolResults.value[tool.id]
  return r && r.renderType === 'references' ? (r.data as ReferenceResult) : null
}

function insertToolText(tool: AiTool, stepText?: string) {
  const value = stepText ?? textResult(tool)?.text
  if (!value) return
  const block = tool.spec?.steps.length ? '\n\n' + value + '\n\n' : value
  emit('insert', block, true)
}

async function adoptKnowledge(cardId: number, content: string) {
  try {
    await aiApi.adoptKnowledge(cardId)
  } catch {
    /* 采纳计数失败不阻断插入 */
  }
  emit('insert', content)
}

async function toggleBind(item: ReferenceItem) {
  if (props.noteId == null || item.id == null) return
  bindingRefId.value = item.id
  try {
    if (item.bound) {
      await aiApi.unbindReference(props.noteId, item.id)
    } else {
      await aiApi.bindReference({ noteId: props.noteId, refId: item.id, source: item.source })
    }
    const refsTool = tools.value.find((t) => t.id === 'references')
    if (refsTool) await runTool(refsTool)
  } catch (error) {
    ElMessage.error(explain(error))
  } finally {
    bindingRefId.value = null
  }
}

// ---------- 飘窗建议 ----------
async function loadSuggestions(previous?: string[]) {
  if (props.noteId == null) {
    suggestions.value = null
    return
  }
  try {
    const revision = generation
    const result = await aiApi.suggest({
      noteId: props.noteId,
      selection: props.selection || undefined,
      previous,
    })
    if (revision === generation) suggestions.value = result
  } catch (error) {
    suggestions.value = null
    if (error instanceof Error && error.message.includes('重新选择')) ElMessage.warning(error.message)
  }
}

/** 换一批建议：把上一轮的问题带给后端，避免重复 */
function reloadSuggestions() {
  const prev = suggestions.value?.suggestions ?? []
  void loadSuggestions(prev.length ? prev : undefined)
}

function useSuggestion(text: string) {
  fillQuestion(text)
}

/** 供书写页把"改写追问"一键填入对话框，让用户继续和助手对话 */
function setQuestion(text: string) {
  fillQuestion(text)
}

/** 把问题填进输入框并切到问答页：放大输入框、聚焦并把光标放到末尾，方便直接改 */
function fillQuestion(text: string) {
  picker.value?.collapse()
  input.value = text
  activeTab.value = 'chat'
  nextTick(() => {
    resizeInput()
    const el = inputRef.value
    if (el) {
      el.focus()
      el.setSelectionRange(el.value.length, el.value.length)
    }
  })
}

/** 输入框随内容自动增高（最多 220px），保证长问题导入后也能看清 */
function resizeInput() {
  const el = inputRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = `${Math.min(Math.max(el.scrollHeight, 36), 220)}px`
}

onMounted(async () => {
  await Promise.all([loadSessions(), props.quickOpen ? null : loadSuggestions(), loadTools()])
})

// 切换笔记时重置面板状态并刷新建议
watch(
  () => props.noteId,
  () => {
    chosen.value = []
    newChat()
    inputMemory={}
    toolResults.value = {}
    actionText.value = null
    void Promise.all([loadSessions(), loadSuggestions()])
  },
)

watch(input, () => nextTick(resizeInput))

function openTools() {
  activeTab.value = 'tools'
  if (!scoped.value && !props.draftAction && !suggestions.value) void loadSuggestions()
}

function quickAction(key: string, instruction?: string) {
  picker.value?.collapse()
  if (key === 'chat') return fillQuestion(input.value)
  if (key === 'plugins') { activeTab.value = 'plugins'; return }
  if (key === 'tools') return openTools()
  activeTab.value = 'tools'
  if (key === 'continue') void doAction(key, instruction)
  if (key === 'polish' || key === 'expand' || key === 'shrink') void doRewrite(key)
}

defineExpose({ setQuestion, quickAction })
</script>

<template>
  <div class="ai">
    <header class="ai__head">
      <div class="ai__title">
        <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M12 4.5l1.7 4.3 4.3 1.7-4.3 1.7L12 16.5l-1.7-4.3-4.3-1.7 4.3-1.7L12 4.5Z" />
          <path d="M18.5 16.5l.7 1.8 1.8.7-1.8.7-.7 1.8-.7-1.8-1.8-.7 1.8-.7.7-1.8Z" />
        </svg>
        <strong>AI 助手</strong>
        <span class="ai__model muted">{{ modelLabel() }}</span>
      </div>
      <div class="ai__head-actions">
        <button class="btn btn--ghost btn--icon" type="button" v-tooltip="'配置模型'" @click="emit('openSettings')">⚙</button>
      </div>
    </header>

    <!-- 未配置提示 -->
    <div v-if="!props.configured" class="ai__banner">
      <p>还没配置模型，对话与改写不可用；文献推荐与背景知识仍能离线使用。</p>
      <button type="button" class="btn btn--sm" @click="emit('openSettings')">去配置模型</button>
    </div>

    <WorkflowPicker ref="workflowPicker" />
    <AiNoteSelection ref="picker" v-model="chosen" :key="noteId ?? 'local'" :scope="noteScope"
      :busy="streaming || busyRewrite || reviewing || !!busyAction || !!busyTool || scopeBusy" />
    <div class="ai__layout">
      <!-- 侧边栏导航：切换主区域内容 -->
      <nav class="ai__nav">
        <button type="button" class="ai__nav-item" :class="{ 'is-active': activeTab === 'tools' }" @click="openTools">
          <span class="ai__nav-label">工具</span>
        </button>
        <button type="button" class="ai__nav-item" :class="{ 'is-active': activeTab === 'plugins' }" @click="activeTab = 'plugins'">
          <span class="ai__nav-label">插件</span>
        </button>
        <button type="button" class="ai__nav-item" :class="{ 'is-active': activeTab === 'chat' }" @click="activeTab = 'chat'">
          <span class="ai__nav-label">问答</span>
        </button>
      </nav>

      <!-- 主内容区 -->
      <div class="ai__main">
        <!-- 工具 -->
        <div v-show="activeTab === 'tools'" class="ai__tab">
          <div v-if="!scoped && suggestions && suggestions.suggestions.length" class="ai__section">
            <div class="ai__section-head">
              <p class="ai__label muted">也许你想问</p>
              <button type="button" class="mini ai__reload" v-tooltip="'换一批问题'" aria-label="换一批问题" @click="reloadSuggestions">
                <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 12a8 8 0 1 1-2.34-5.66" /><path d="M20 4v4h-4" /></svg>
              </button>
            </div>
            <div class="ai__suggestions">
              <button
                v-for="(s, i) in suggestions.suggestions"
                :key="i"
                type="button"
                class="chip chip--click"
                @click="useSuggestion(s)"
              >
                {{ s }}
              </button>
            </div>
          </div>

          <AiNoteRewrites v-if="scoped" :key="scopeKey" ref="batchRewrite" :scope="noteScope"
            :prepare="prepare" :busy="reviewing || !!busyTool || !!busyAction || streaming"
            @busy="scopeBusy = $event" @applied="applied" />
          <div v-else class="ai__section">
            <p class="ai__label muted">改写（先选中文字）</p>
            <div class="ai__actions">
              <button type="button" class="btn btn--sm" :disabled="busyRewrite || reviewing" @click="doRewrite('polish')">润色</button>
              <button type="button" class="btn btn--sm" :disabled="busyRewrite || reviewing" @click="doRewrite('expand')">扩写</button>
              <button type="button" class="btn btn--sm" :disabled="busyRewrite || reviewing" @click="doRewrite('shrink')">缩写</button>
            </div>
          </div>

          <div class="ai__section">
            <p class="ai__label muted">快捷动作</p>
            <div class="ai__actions">
              <button
                v-for="(label, action) in ACTION_LABELS"
                :key="action"
                type="button"
                class="btn btn--sm"
                :disabled="!!busyAction || scopedRunning"
                @click="doAction(action)"
              >
                {{ busyAction === action ? '…' : label }}
              </button>
            </div>
          </div>

          <div v-if="busyRewrite || busyAction" class="ai__thinking">
            <span class="ai__thinking-dots" aria-hidden="true"><i></i><i></i><i></i></span>
            <span class="muted">正在思考…</span>
          </div>

          <div v-if="actionText" class="ai__result">
            <div class="ai__result-head">
              <strong>{{ ACTION_LABELS[actionText.action] ?? actionText.action }}结果</strong>
              <button type="button" class="mini" @click="actionText = null">✕</button>
            </div>
            <div class="ai__text" v-html="renderMarkdown(actionText.text)"></div>
            <div class="ai__result-foot">
              <button type="button" class="btn btn--sm btn--primary" @click="insertAction">插入正文</button>
            </div>
          </div>
        </div>

        <!-- 插件（动态工具） -->
        <div v-if="activeTab === 'plugins'" class="ai__tab">
          <PluginEntries :note-id="noteId" :selection="selection" :multiple="scoped" :pending="pendingSave" @insert="text=>emit('insert',text,true)"/>
          <div v-if="toolsError" class="ai__reason" role="alert">
            {{ toolsError }} <button type="button" class="btn btn--sm" @click="loadTools">重新加载</button>
          </div>
          <p v-if="testingExtension && visibleTools.some(testing)" class="ai__reason">请核对插件权限和联网内容后再执行。</p>
          <section v-if="agentTools.length && configured" class="ai__section">
            <strong>委托写作助手</strong>
            <p class="ai__reason muted">模型将读取{{ scoped ? '勾选的笔记' : '选区或正文' }}并选择工具。结果会交给模型，文献检索可能联网。扩展发起的联网操作需另行确认。</p>
            <details class="agent-tools">
              <summary>允许调用的工具 · {{ selectedTools.length }} / {{ agentTools.length }}</summary>
              <p v-if="agentTools.length > 40" class="muted">每次最多选择 40 个工具。</p>
              <label v-for="tool in agentTools" :key="tool.id">
                <input type="checkbox" v-model="selectedTools" :value="tool.id"
                  :disabled="pluginBusy || (selectedTools.length >= 40 && !selectedTools.includes(tool.id))" />
                {{ tool.name }}{{ tool.outbound ? ' · 需确认' : '' }}
              </label>
            </details>
            <textarea v-model="goal" class="field" style="width:100%" rows="3" maxlength="2000"
              placeholder="例如，汇总未完成事项，按优先级整理成周报" />
            <button class="btn btn--sm btn--primary" :disabled="pluginBusy || !goal.trim() || !selectedTools.length" @click="runAgent">
              {{ busyTool === 'agent' ? '处理中…' : '开始任务' }}
            </button>
            <div v-if="answer" class="ai__result">
              <p class="muted">实际调用 · {{ answer.steps.join(' → ') || '暂无调用' }}</p>
              <div v-if="answer.text" class="ai__text" v-html="renderMarkdown(answer.text)"></div>
              <template v-if="answer.pending">
                <strong>待确认 · {{ pendingTool?.name ?? answer.pending.toolId }}</strong>
                <p>{{ answer.pending.description }}</p>
                <pre class="ext-text">{{ JSON.stringify(answer.pending.args, null, 2) }}</pre>
                <button class="btn btn--sm btn--primary" :disabled="pluginBusy || !pendingTool" @click="previewSuggestion">预览联网请求</button>
                <button class="btn btn--sm" :disabled="pluginBusy" @click="delete answer.pending">取消</button>
              </template>
              <button v-else-if="resumeTicket" class="btn btn--sm btn--primary"
                :disabled="pluginBusy || (!scoped && props.pendingSave)" @click="resumeAgent">将结果交给模型继续</button>
              <button v-else-if="answer.text" class="btn btn--sm" @click="emit('insert', answer.text)">插入正文</button>
            </div>
          </section>
          <div class="ai__section-head">
            <RouterLink :to="{path: '/settings', query: {section: 'types', type: noteType?.id}}">
              配置「{{ noteType?.name ?? '当前类型' }}」插件
            </RouterLink>
            <button v-if="tools.some(t => !selectedForType(t) && !testing(t))" type="button" class="btn btn--sm"
              @click="showAllPlugins = !showAllPlugins">{{ showAllPlugins ? '只看当前类型' : '临时查看全部' }}</button>
          </div>
          <p v-if="!visibleTools.length && !toolsError" class="muted">
            此类型还没有快捷工具。可以按类型选择工具，或前往<RouterLink to="/market">插件市场</RouterLink>安装。
          </p>
          <div v-for="tool in visibleTools" :id="'ai-tool-' + tool.id" :key="tool.id" class="ai__section">
            <div class="ai__section-head">
              <div class="ai__tool-title">
                <strong>{{ tool.name }}</strong>
                <span class="chip chip--dim">{{ testing(tool) ? '试用' : extension(tool) ? '扩展' : tool.origin === 'builtin' ? '内置' : '我的' }}</span>
              </div>
              <button v-if="!extension(tool)" type="button" class="btn btn--sm btn--scene" :disabled="pluginBusy" @click="runTool(tool)">
                {{ busyTool === tool.id ? '运行中…' : tool.outbound ? '预览发送' : '运行' }}
              </button>
            </div>
            <p v-if="tool.description" class="ai__reason muted">{{ tool.description }}</p>
            <p v-if="toolResults[tool.id]?.condensed" class="ai__reason muted">长文已按篇摘录，结果仅覆盖摘录内容。</p>
            <p v-if="!scoped && tool.spec?.steps.some(s=>Object.values(s.bind).includes('selected'))" class="ai__reason muted">{{selection?'已选中 '+selection.length+' 个字符':'请先在编辑器中选中要整理的内容'}}</p>

            <AppSelect v-if="tool.spec?.steps.length" :model-value="trialStep[tool.id] ?? ''"
              aria-label="试运行范围" :disabled="pluginBusy"
              :options="trialOptions(tool)"
              @update:model-value="setTrialStep(tool.id, $event)" />
            <p v-if="extension(tool)&&tool.spec" class="muted ai__reason" v-for="(v,k) in tool.spec?.variables" :key="k">{{k}} ← {{v.target.name}} · {{v.label}}</p>
            <ExtensionArguments v-if="extension(tool)" :key="tool.id + ':' + noteId + ':' + scopeKey" :scoped="scoped"
              :schema="tool.inputSchema" :busy="pluginBusy"
              :label="busyTool === tool.id ? '运行中…' : tool.outbound ? '预览联网请求' : '运行'"
              @run="(args, field) => runTool(tool, args, false, field)" />

            <!-- 文本结果 -->
            <div v-if="textResult(tool)" class="ai__result">
              <div class="ai__result-head">
                <strong>{{ tool.name }}结果</strong>
                <button type="button" class="mini" @click="clearToolResult(tool.id)">✕</button>
              </div>
              <pre v-if="extension(tool)" class="ext-text">{{ textResult(tool)!.text }}</pre>
              <div v-else class="ai__text" v-html="renderMarkdown(textResult(tool)!.text)"></div>
              <div v-if="textResult(tool)?.ui" class="ext-table">
                <table>
                  <caption>{{ textResult(tool)!.ui!.title }}</caption>
                  <thead><tr><th v-for="(label, c) of textResult(tool)!.ui!.columns" :key="c">{{ label }}</th></tr></thead>
                  <tbody>
                    <tr v-for="(row, r) of textResult(tool)!.ui!.rows" :key="r">
                      <td v-for="(cell, c) of row" :key="c">{{ cell }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <details v-for="(p,i) in textResult(tool)?.previews" :key="i">
                <summary>{{p.label}}</summary><pre class="ext-text">{{p.text}}</pre>
                <button v-if="p.action==='copy'" class="btn btn--sm" @click="copyResult(tool,p.text)">复制这一步</button>
                <button v-if="p.action==='insert'&&textResult(tool)?.insertable" class="btn btn--sm" @click="insertToolText(tool,p.text)">确认插入这一步</button>
              </details>
              <div class="ai__result-foot">
                <button type="button" class="btn btn--sm" @click="copyResult(tool)">复制结果</button>
                <button type="button" v-if="textResult(tool)?.insertable" class="btn btn--sm btn--primary" @click="insertToolText(tool)">{{ scoped ? '插入当前笔记' : textResult(tool)?.action==='insert'?'确认插入':'插入正文' }}</button>
              </div>
            </div>

            <!-- 卡片结果 -->
            <div v-else-if="cardsResult(tool)" class="ai__result">
              <div class="ai__result-head">
                <strong>{{ tool.name }}</strong>
                <button type="button" class="mini" @click="clearToolResult(tool.id)">✕</button>
              </div>
              <p class="ai__reason muted">{{ cardsResult(tool)!.reason }}</p>
              <p v-if="!cardsResult(tool)!.cards.length" class="muted">没有命中相关卡片。</p>
              <div v-for="card in cardsResult(tool)!.cards" :key="card.id" class="kcard">
                <div class="kcard__head">
                  <strong>{{ card.title }}</strong>
                  <span class="chip">{{ card.category }}</span>
                </div>
                <p class="kcard__content">{{ card.content }}</p>
                <div class="kcard__foot">
                  <span v-if="card.source" class="muted">出处：{{ card.source }}</span>
                  <button type="button" class="btn btn--sm" @click="adoptKnowledge(card.id, card.content)">采纳进正文</button>
                </div>
              </div>
            </div>

            <!-- 文献结果 -->
            <div v-else-if="refsResult(tool)" class="ai__result">
              <div class="ai__result-head">
                <strong>{{ tool.name }}</strong>
                <button type="button" class="mini" @click="clearToolResult(tool.id)">✕</button>
              </div>
              <p class="ai__reason muted">{{ refsResult(tool)!.reason }}</p>
              <p v-if="!refsResult(tool)!.online && refsResult(tool)!.onlineError" class="ai__reason muted ai__reason--warn">
                联网原因：{{ refsResult(tool)!.onlineError }}
              </p>
              <p v-if="!refsResult(tool)!.items.length" class="muted">没有找到相关文献。</p>
              <div v-for="item in refsResult(tool)!.items" :key="item.id ?? item.title" class="ref">
                <div class="ref__head">
                  <strong>{{ item.title }}</strong>
                  <span v-if="item.pubYear" class="chip">{{ item.pubYear }}</span>
                  <span v-if="item.source === 'online'" class="chip">联网</span>
                </div>
                <p v-if="item.authors || item.journal" class="ref__meta muted">{{ [item.authors, item.journal].filter(Boolean).join(' · ') }}</p>
                <p v-if="item.reason" class="ref__why muted">{{ item.reason }}</p>
                <div class="ref__foot">
                  <a v-if="item.url || item.doi" class="lnk" :href="item.url || `https://doi.org/${item.doi}`" target="_blank" rel="noopener">打开原文</a>
                  <button
                    v-if="item.id != null && noteId != null"
                    type="button"
                    class="btn btn--sm"
                    :disabled="bindingRefId === item.id"
                    @click="toggleBind(item)"
                  >
                    {{ item.bound ? '解除绑定' : '绑定到当前笔记' }}
                  </button>
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- 问答 -->
        <div v-else-if="activeTab === 'chat'" class="ai__tab ai__tab--chat">
          <div v-if="scoped" class="ai__chat-head">
            <span class="muted">仅参考勾选的 {{ chosen.length }} 篇 · 临时对话</span>
            <button class="mini" @click="newChat">新对话</button>
          </div>
          <div v-else class="ai__chat-head">
            <AppSelect class="ai__sessions" aria-label="选择对话" :model-value="String(sessionId ?? '')"
              :options="[{ value: '', label: '＋ 新对话' }, ...sessions.map(s => ({
                value: String(s.id), label: s.title || '会话 ' + s.id
              }))]" @update:model-value="pickSession(String($event))" />
            <button v-if="sessionId" type="button" class="mini" @click="newChat">重置</button>
          </div>

          <div ref="chatList" class="ai__messages">
            <p v-if="scoped && streaming" class="muted">正在阅读勾选的笔记…</p>
            <div v-if="!messages.length" class="ai__empty">
              <span class="ai__empty-icon" aria-hidden="true">✨</span>
              <strong>开启你的第一次对话吧</strong>
            </div>
            <div v-for="(m, i) in messages" :key="i" class="msg" :class="`msg--${m.role}`">
              <div class="msg__text" v-html="m.content ? renderMarkdown(m.content) : (streaming && i === messages.length - 1 ? '正在想…' : '')"></div>
              <button v-if="m.role==='assistant' && m.content && !streaming" class="mini" type="button" @click="emit('insert',m.content)">插入正文</button>
            </div>
          </div>

          <div class="ai__input">
            <textarea
              ref="inputRef"
              :disabled="scoped && streaming"
              v-model="input"
              class="field ai__textarea"
              rows="1"
              :placeholder="scoped ? '综合提问，回答将标注来源' : '问点什么，或让助手起个头'"
              @keydown.enter.exact.prevent="send"
            ></textarea>
            <button v-if="streaming" type="button" class="btn btn--sm" @click="stopChat">停止</button>
            <button v-else-if="retryQuestion" type="button" class="btn btn--sm" @click="input=retryQuestion">重新提问</button>
            <button type="button" class="btn btn--primary btn--sm" :disabled="scopedRunning || streaming || !input.trim()" @click="send">
              {{ streaming ? '…' : '发送' }}
            </button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.agent-tools { font-size: 12px; overflow-wrap: anywhere; }
.agent-tools summary { cursor: pointer; color: var(--brand-text); }
.agent-tools label { display: block; }
.ext-text { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; font-size: 12px; }
.ext-table { overflow-x: auto; }
.ext-table table { border-collapse: collapse; width: 100%; text-align: left; font-size: 12px; }
.ext-table th, .ext-table td { padding: 6px; border-bottom: 1px solid var(--paper-line); }
.ext-table th { background: var(--paper-muted); }
:global(.plugin-preview .el-message-box__title) { overflow-wrap: anywhere; }
:global(.plugin-preview .el-message-box__message) {
  max-height: 50vh;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.ai {
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  position: relative;
  background: var(--paper-surface);
  border-left: 1px solid var(--paper-line);
}

.ai__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  padding: var(--sp-3) var(--sp-3);
  border-bottom: 1px solid var(--paper-line-soft);
}

.ai__title {
  display: flex;
  align-items: center;
  gap: 7px;
  min-width: 0;
}

.ai__title strong {
  font-size: 14px;
  white-space: nowrap;
  flex-shrink: 0;
}

.ai__model {
  font-size: 11px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ai__head-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

/* 侧边栏 + 主内容区布局 */
.ai__layout {
  flex: 1;
  min-height: 0;
  display: flex;
}

.ai__nav {
  flex: none;
  width: 64px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: var(--sp-2) var(--sp-1);
  border-left: 1px solid var(--paper-line);
  background: var(--paper-muted);
  order: 2;
}

.ai__nav-item {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 9px 4px;
  border: 0;
  border-radius: var(--r-sm);
  background: none;
  color: var(--ink-2);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease), color var(--dur-fast) var(--ease);
}

.ai__nav-item:hover {
  background: var(--brand-soft);
  color: var(--brand-text);
}

.ai__nav-item.is-active {
  background: var(--brand-soft-strong);
  color: var(--brand-text);
  font-weight: 600;
}

.ai__nav-label {
  line-height: 1.2;
  text-align: center;
}

.ai__main {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  order: 1;
}

.ai__tab {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: var(--sp-3);
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
}

.ai__tab--chat {
  overflow: hidden;
  gap: var(--sp-2);
}

.ai__banner {
  margin: var(--sp-3) var(--sp-3) 0;
  padding: 10px 12px;
  border-radius: var(--r-md);
  border: 1px solid var(--warn);
  background: color-mix(in srgb, var(--warn) 12%, var(--paper-surface));
  font-size: 12px;
  line-height: 1.6;
  display: grid;
  gap: 8px;
  justify-items: start;
}

.ai__section {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.ai__label {
  font-size: 11px;
  letter-spacing: 0.05em;
}

.ai__section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
}

.ai__tool-title {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
}

.ai__tool-title strong {
  font-size: 13px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chip--dim {
  background: var(--paper-muted);
  color: var(--ink-3);
}

.ai__reload {
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.ai__reload:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.ai__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.btn--scene {
  flex: none;
  border-color: var(--brand-line);
  background: var(--brand-soft);
  color: var(--brand-text);
}

.btn--scene:hover {
  background: var(--brand-soft-strong);
}

.ai__suggestions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip--click {
  cursor: pointer;
  background: var(--paper-raised);
}

.chip--click:hover {
  border-color: var(--brand-line);
  color: var(--brand-text);
}

.ai__thinking {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: var(--sp-3);
  border: 1px solid var(--brand-line);
  border-radius: var(--r-md);
  background: var(--paper-raised);
}

.ai__thinking-dots {
  display: inline-flex;
  gap: 4px;
}

.ai__thinking-dots i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--brand-base);
  animation: ai-thinking-blink 1.2s infinite ease-in-out;
}

.ai__thinking-dots i:nth-child(2) {
  animation-delay: 0.2s;
}

.ai__thinking-dots i:nth-child(3) {
  animation-delay: 0.4s;
}

@keyframes ai-thinking-blink {
  0%,
  80%,
  100% {
    opacity: 0.25;
    transform: scale(0.8);
  }
  40% {
    opacity: 1;
    transform: scale(1);
  }
}

.ai__result {
  border: 1px solid var(--brand-line);
  background: var(--paper-raised);
  border-radius: var(--r-md);
  padding: var(--sp-3);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}

.ai__result-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
}

.ai__result-head strong {
  font-size: 13px;
}

.ai__result-actions {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

.mini {
  border: 0;
  background: none;
  color: var(--ink-3);
  font-size: 11px;
  cursor: pointer;
  padding: 2px 4px;
}

.mini:hover {
  color: var(--brand-text);
}

.ai__explain,
.ai__reason,
.ai__hint {
  font-size: 12px;
  line-height: 1.6;
}

.ai__reason--warn {
  color: color-mix(in srgb, var(--warn) 80%, var(--ink));
}

.ai__text {
  font-size: 13px;
  line-height: 1.7;
  word-break: break-word;
}

.ai__result-foot {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
  margin-top: 2px;
}

.diff {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--sp-2);
}

.diff__col {
  border: 1px solid var(--paper-line);
  border-radius: var(--r-sm);
  padding: 8px 10px;
  background: var(--paper-muted);
  min-width: 0;
}

.diff__col--new {
  border-color: color-mix(in srgb, var(--ok) 40%, var(--paper-line));
  background: color-mix(in srgb, var(--ok) 8%, var(--paper-surface));
}

.diff__tag {
  font-size: 11px;
  margin-bottom: 4px;
}

.diff__text {
  font-size: 12.5px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.kcard,
.ref {
  border: 1px solid var(--paper-line);
  border-radius: var(--r-sm);
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
  gap: 5px;
  background: var(--paper-surface);
}

.kcard__head,
.ref__head {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.kcard__head strong,
.ref__head strong {
  font-size: 13px;
}

.kcard__content {
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--ink-2);
}

.kcard__foot,
.ref__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
  font-size: 11px;
}

.ref__meta,
.ref__why {
  font-size: 12px;
  line-height: 1.6;
}

.lnk {
  color: var(--brand-text);
  font-size: 12px;
}

.ai__chat-head {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
}

.ai__sessions {
  --select-height: 28px;
  flex: 1;
  font-size: 12px;
}

.ai__messages {
  flex: 1;
  min-height: 80px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}

.ai__empty {
  margin: auto;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--sp-2);
  text-align: center;
  padding: var(--sp-5) var(--sp-3);
}

.ai__empty-icon {
  font-size: 26px;
  line-height: 1;
  opacity: 0.55;
}

.ai__empty strong {
  font-size: 14px;
  color: var(--ink-2);
}

.ai__empty p {
  font-size: 12px;
  max-width: 220px;
  line-height: 1.7;
}

.msg {
  display: flex;
}

.msg--user {
  justify-content: flex-end;
}

.msg--user .msg__text {
  background: var(--brand-soft-strong);
  color: var(--brand-text);
}

.msg--assistant .msg__text {
  background: var(--paper-muted);
  color: var(--ink);
}

.msg__text {
  max-width: 86%;
  padding: 7px 10px;
  border-radius: var(--r-md);
  font-size: 12.5px;
  line-height: 1.7;
  word-break: break-word;
}

/* AI 返回的 Markdown 样式：v-html 生成的标签不受 scoped 约束，需用 :deep 穿透 */
.msg__text :deep(p),
.ai__text :deep(p) {
  margin: 0;
}

.msg__text :deep(p + p),
.ai__text :deep(p + p) {
  margin-top: 6px;
}

.msg__text :deep(h1),
.msg__text :deep(h2),
.msg__text :deep(h3),
.msg__text :deep(h4),
.msg__text :deep(h5),
.msg__text :deep(h6),
.ai__text :deep(h1),
.ai__text :deep(h2),
.ai__text :deep(h3),
.ai__text :deep(h4),
.ai__text :deep(h5),
.ai__text :deep(h6) {
  margin: 8px 0 4px;
  font-weight: 700;
  line-height: 1.4;
}

.msg__text :deep(h1),
.ai__text :deep(h1) { font-size: 1.4em; }
.msg__text :deep(h2),
.ai__text :deep(h2) { font-size: 1.3em; }
.msg__text :deep(h3),
.ai__text :deep(h3) { font-size: 1.2em; }
.msg__text :deep(h4),
.ai__text :deep(h4) { font-size: 1.1em; }
.msg__text :deep(h5),
.ai__text :deep(h5) { font-size: 1.05em; }
.msg__text :deep(h6),
.ai__text :deep(h6) { font-size: 1em; }

.msg__text :deep(ul),
.msg__text :deep(ol),
.ai__text :deep(ul),
.ai__text :deep(ol) {
  margin: 6px 0;
  padding-left: 20px;
}

.msg__text :deep(li),
.ai__text :deep(li) {
  margin: 2px 0;
}

.msg__text :deep(code),
.ai__text :deep(code) {
  font-family: var(--font-mono);
  font-size: 0.92em;
  padding: 1px 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--brand-base) 10%, transparent);
}

.msg__text :deep(pre),
.ai__text :deep(pre) {
  margin: 8px 0;
  padding: 8px 10px;
  border-radius: var(--r-sm);
  background: color-mix(in srgb, var(--paper-muted) 70%, transparent);
  overflow-x: auto;
  white-space: pre-wrap;
  word-break: break-word;
}

.msg__text :deep(pre code),
.ai__text :deep(pre code) {
  padding: 0;
  background: none;
}

.msg__text :deep(blockquote),
.ai__text :deep(blockquote) {
  margin: 6px 0;
  padding: 2px 10px;
  border-left: 3px solid var(--brand-line);
  color: var(--ink-2);
}

.msg__text :deep(hr),
.ai__text :deep(hr) {
  margin: 8px 0;
  border: 0;
  border-top: 1px solid var(--paper-line);
}

.msg__text :deep(a),
.ai__text :deep(a) {
  color: var(--brand-text);
  text-decoration: underline;
}

.ai__input {
  display: flex;
  gap: var(--sp-2);
  align-items: flex-end;
}

.ai__textarea {
  flex: 1;
  min-height: 36px;
  max-height: 220px;
  resize: none;
  overflow-y: auto;
}
</style>
