<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch, type CSSProperties } from 'vue'
import { ElMessage } from 'element-plus'
import type Vditor from 'vditor'
import { aiApi } from '@/api'
import { aiPreferences, pauseDelay, predictionDelay, predictionFailed, predictionInput, preferenceSignal, takePredictionSlot } from '@/utils/aiPreferences'
import { useUserStore } from '@/stores/user'
import { caret, editorRange, insertPlain, surface, type Caret } from './editorPosition'

const props = defineProps<{
  editor: Vditor
  noteId?: number
  draftCompletion?: boolean
  title: string
  noteType: number
  blocked: boolean
  configured: boolean
}>()
const emit = defineEmits<{ changed: []; action: [key: string, instruction?: string]; selection: [] }>()
const user = useUserStore()
const prefs = computed(() => aiPreferences(user.profile?.aiFeatureMap))
const host = props.editor.vditor.element
const shell = host.parentElement!
const layer = ref<HTMLElement>()
const bar = ref<HTMLElement>()
const ghost = ref<HTMLElement>()
const suggestion = ref('')
const ghostStyle = ref<CSSProperties>({})
const barStyle = ref<CSSProperties>({})
type Menu = 'icon' | 'write' | 'selected' | 'suggestion'
const menu = ref<Menu>()
const options = {
  icon: { open: '✦' },
  write: { continue: '续写', chat: '问 AI', plugins: '插件' },
  selected: { polish: '润色', expand: '扩写', shrink: '缩写', plugins: '插件', tools: '更多' },
  suggestion: { accept: '采纳 Tab', refresh: '换一个', ignore: '忽略 Esc' },
}
let composing = false
let dragging = false
let version = 0
let lastContext = ''
let lastPrediction = 0
let inserting = false
let sequence = 0
let target: Caret | undefined
let request: AbortController | undefined
let hover: number | undefined
let close: number | undefined
let timer: number | undefined
let anchor: DOMRect
const keyboardIndex = ref(-1)
const events = new AbortController()
const signal = events.signal

function canPredict() {
  return (!!props.noteId || props.draftCompletion) && prefs.value.automatic && (props.configured || !!prefs.value.models.completion)
}
function blocked() {
  return document.hidden || props.blocked || composing || dragging || !matchMedia('(pointer: fine)').matches
}
function hideMenu() {
  clearTimeout(hover)
  clearTimeout(close)
  keyboardIndex.value = -1
  menu.value = undefined
}
function cancel() {
  hideMenu()
  clearTimeout(timer)
  timer = undefined
  sequence++
  request?.abort()
  request = undefined
  target = undefined
  suggestion.value = ''
  shell.style.removeProperty('--companion-space')
}
watch(() => [props.blocked, props.noteId, props.draftCompletion, props.noteType, props.title, props.configured, prefs.value], () => {
  lastContext = ''
  cancel()
})

function current() {
  if (!target || blocked()) return
  const pos = caret(props.editor)
  if (pos && pos.root === target.root && pos.block === target.block && pos.offset === target.offset
      && pos.before === target.before && pos.after === target.after) return pos
}

function position(rect: DOMRect, width: number, height: number, above: boolean) {
  const box = shell.getBoundingClientRect()
  const top = rect.top - box.top - height - 6
  const bottom = rect.bottom - box.top + 6
  const y = (above && top >= 0) || bottom + height > box.height ? top : bottom
  return {
    left: Math.max(0, Math.min(rect.left - box.left, box.width - width - 4)) + 'px',
    top: Math.max(0, Math.min(y, box.height - height)) + 'px',
  }
}

async function show(kind: Menu, rect: DOMRect, keyboard = false) {
  hideMenu()
  anchor = rect
  menu.value = kind
  keyboardIndex.value = keyboard ? 0 : -1
  await nextTick()
  if (!bar.value || menu.value !== kind) return
  barStyle.value = position(rect, bar.value.offsetWidth, bar.value.offsetHeight, kind === 'selected' || kind === 'suggestion')
}

async function preview(text: string, pos: Caret) {
  hideMenu()
  const box = shell.getBoundingClientRect()
  const bounds = pos.root.getBoundingClientRect()
  const { rect } = pos
  if (rect.top < bounds.top || rect.bottom > bounds.bottom) return cancel()
  const style = getComputedStyle(pos.block)
  const block = pos.block.getBoundingClientRect()
  const line = parseFloat(style.lineHeight) || parseFloat(style.fontSize) * 1.85
  const left = Math.max(bounds.left, block.left) + parseFloat(style.paddingLeft)
  const right = Math.min(bounds.right, block.right) - parseFloat(style.paddingRight)
  const nextLine = right - rect.right < parseFloat(style.fontSize)
  const top = rect.top + (rect.height - line) / 2 + (nextLine ? line : 0)
  // 灰字是编辑器外的独立图层。首行缩进到光标处，后续行回到正文左侧。
  const inline: CSSProperties = {
    left: left - box.left + 'px', top: top - box.top + 'px',
    width: Math.max(0, right - left) + 'px',
    textIndent: (nextLine ? 0 : Math.max(0, rect.right - left + 1)) + 'px',
    fontSize: style.fontSize, fontFamily: style.fontFamily, lineHeight: line + 'px',
    fontWeight: style.fontWeight, letterSpacing: style.letterSpacing,
    whiteSpace: 'pre-wrap', overflowWrap: 'anywhere',
  }
  const id = sequence
  suggestion.value = text
  ghostStyle.value = { ...inline, visibility: 'hidden' }
  await nextTick()
  if (sequence !== id) return
  const el = ghost.value
  if (!el || !current()) return cancel()
  const room = pos.after.trim()
    ? (pos.block === pos.root ? rect.top + (rect.height + line) / 2 : block.bottom)
    : bounds.bottom
  if (pos.inline && top + el.offsetHeight <= Math.min(room + 1, bounds.bottom, box.bottom)) {
    ghostStyle.value = inline
  } else {
    ghostStyle.value = { visibility: 'hidden' }
    await nextTick()
    if (sequence !== id) return
    if (!current()) return cancel()
    // 段中不挤动原文。若光标下方已有文字，在下方空白处展示预览。
    const area = position(rect, el.offsetWidth, el.offsetHeight, false)
    const range = document.createRange()
    range.selectNodeContents(pos.root)
    const lines = Array.from(range.getClientRects()).filter(r => r.height < 60)
    let y = parseFloat(area.top) + box.top
    const x = parseFloat(area.left) + box.left
    for (const r of lines) {
      if (r.bottom > y && r.top < y + el.offsetHeight && r.left < x + el.offsetWidth && r.right > x)
        y = r.bottom + 4
    }
    if (y + el.offsetHeight <= box.bottom && !(pos.root instanceof HTMLTextAreaElement)) {
      area.top = y - box.top + 'px'
    } else {
      // 整屏都是正文时预留独立区域，避免浮层挡住后文。
      const height = el.offsetHeight + 8
      shell.style.setProperty('--companion-space', height + 'px')
      area.top = box.height - height + 4 + 'px'
    }
    ghostStyle.value = area
  }
}

async function predict(previous?: string) {
  const userId = user.profile?.id
  if (!userId || !canPredict() || blocked() || request) return
  const pos = current()
  if (!pos || (suggestion.value && !previous)) return
  const before = pos.before.slice(-1200)
  const after = pos.after.slice(0, 250)
  const context = JSON.stringify([before, after])
  if (!previous) {
    if (context === lastContext && Date.now() - lastPrediction < 30000) return cancel()
    if (!takePredictionSlot(userId)) return cancel()
  }
  lastContext = context
  lastPrediction = Date.now()
  cancel()
  const id = sequence
  const revision = version
  const noteId = props.noteId
  target = pos
  request = new AbortController()
  try {
    const text = await aiApi.completion({
      noteId, version, title: props.title.slice(0, 255), noteType: props.noteType,
      before, after, previous,
    }, request.signal)
    if (id !== sequence || revision !== version || noteId !== props.noteId) return
    const live = current()
    if (!live) return cancel()
    if (text) await preview(text, live)
    else if (previous) ElMessage.info('暂时没有合适的建议')
  } catch (error) {
    if (sequence !== id) return
    predictionFailed(userId)
    if (previous) ElMessage.info(error instanceof Error ? error.message : '预测暂不可用')
  } finally {
    if (sequence === id) {
      request = undefined
      if (!suggestion.value) target = undefined
    }
  }
}

function input(type: string) {
  cancel()
  if (blocked() || inserting) return
  version++
  if (!canPredict() || !user.profile) return
  const delay = predictionDelay(user.profile.id)
  // 模型失败后暂缓，不在用户早已停笔时重试。
  if (delay > 4000) return
  const pos = caret(props.editor)
  if (!pos || !predictionInput(type, pos.before)) return
  target = pos
  timer = window.setTimeout(() => {
    timer = undefined
    if (current()) void predict()
  }, Math.max(pauseDelay(pos.before), delay))
}

function accept() {
  const text = suggestion.value
  if (!text || ghostStyle.value.visibility === 'hidden' || !canPredict() || !current()) return false
  cancel()
  const editor = props.editor
  // Vditor 的撤销栈默认等 800ms 才记一笔。采纳前后分别记录，避免连带撤销刚输入的文字。
  editor.vditor.undo?.addToUndoStack(editor.vditor)
  inserting = true
  try { insertPlain(editor, text) } finally { inserting = false }
  editor.vditor.undo?.addToUndoStack(editor.vditor)
  emit('changed')
  return true
}

function run(key: string) {
  if (key === 'open') return show('write', anchor)
  if (key === 'accept') return accept()
  if (key === 'refresh' && current()) return predict(suggestion.value)
  if (key === 'continue') {
    const pos = caret(props.editor)
    if (!pos) return ElMessage.info('请先点击想要续写的位置')
    cancel()
    emit('action', key, '请从实时草稿的光标处续写，衔接已有后文。前文：' + pos.before.slice(-1200) + '\n后文：' + pos.after.slice(0, 250))
    return
  }
  cancel()
  if (key !== 'ignore' && key !== 'refresh') emit('action', key)
}

function selection(keyboard = false) {
  if (blocked()) return
  if (target && !current()) cancel()
  const root = surface(props.editor)
  if (!root || root !== document.activeElement) return
  emit('selection')
  const selected = props.editor.getSelection()?.trim()
  if (!selected && menu.value === 'selected') hideMenu()
  if (!keyboard && (!selected || !prefs.value.toolbar)) return
  if (keyboard && !suggestion.value) cancel()
  const rect = editorRange(root)?.getBoundingClientRect() ?? root.getBoundingClientRect()
  if (suggestion.value && ghost.value) void show('suggestion', suggestionRect(ghost.value), keyboard)
  else void show(selected ? 'selected' : 'write', rect, keyboard)
}

function keydown(e: KeyboardEvent) {
  if (blocked() || e.isComposing || e.keyCode === 229) return
  if (e.altKey && e.code === 'Slash') selection(true)
  else if (e.key === 'Escape' && (target || menu.value || timer)) cancel()
  else if (e.key === 'Tab' && !e.shiftKey && !e.altKey && !e.metaKey && !e.ctrlKey && accept()) { /* 已采纳 */ }
  else if (menu.value && keyboardIndex.value >= 0 && ['ArrowLeft', 'ArrowRight', 'Enter'].includes(e.key)) {
    const keys = Object.keys(options[menu.value])
    if (e.key === 'Enter') void run(keys[keyboardIndex.value]!)
    else keyboardIndex.value = (keyboardIndex.value + (e.key === 'ArrowLeft' ? -1 : 1) + keys.length) % keys.length
  } else {
    if (e.key.length === 1 || /^(Arrow|Home|End|Delete|Backspace|Enter|Tab)/.test(e.key)) cancel()
    return
  }
  e.preventDefault()
  e.stopImmediatePropagation()
}

function move(e: PointerEvent) {
  clearTimeout(hover)
  if (blocked() || e.buttons || !prefs.value.toolbar || !surface(props.editor)?.contains(e.target as Node)) return
  if (suggestion.value || menu.value === 'selected' || props.editor.getSelection()?.trim()) return
  if (menu.value) {
    const box = bar.value?.getBoundingClientRect()
    if (box && e.clientX > box.left - 24 && e.clientX < box.right + 24 &&
        e.clientY > box.top - 24 && e.clientY < box.bottom + 24) return
    hideMenu()
  }
  hover = window.setTimeout(() => {
    if (!blocked() && !suggestion.value && !menu.value) void show('icon', new DOMRect(e.clientX + 14, e.clientY + 8))
  }, 500)
}
function leaveBar() {
  if (menu.value !== 'selected') close = window.setTimeout(hideMenu, 250)
}
function enterBar() {
  clearTimeout(close)
  if (menu.value === 'icon') {
    cancel()
    void show('write', anchor)
  }
}
function suggestionRect(el: HTMLElement, y?: number) {
  const lines = Array.from(el.firstElementChild?.getClientRects() ?? [])
  return lines.find(r => y != null && y >= r.top && y <= r.bottom) ?? lines[0] ?? el.getBoundingClientRect()
}
function ghostMenu(event: PointerEvent) {
  if (prefs.value.toolbar && ghost.value) void show('suggestion', suggestionRect(ghost.value, event.clientY))
}

const resize = new ResizeObserver(cancel)
onMounted(() => {
  resize.observe(shell)
  host.addEventListener('input', event => {
    if (event.target !== surface(props.editor) || !(event instanceof InputEvent) || event.isComposing) return
    input(event.inputType)
  }, { signal })
  host.addEventListener('compositionstart', () => { composing = true; cancel() }, { signal, capture: true })
  host.addEventListener('compositionend', e => {
    composing = false
    if (e.data && e.target === surface(props.editor)) queueMicrotask(() => input('insertFromComposition'))
  }, { signal })
  document.addEventListener('visibilitychange', cancel, { signal })
  host.addEventListener('keydown', keydown, { signal, capture: true })
  host.addEventListener('pointermove', move, { signal })
  host.addEventListener('pointerdown', () => { dragging = true; cancel() }, { signal, capture: true })
  document.addEventListener('pointerup', () => {
    if (dragging) { dragging = false; selection() }
  }, { signal })
  document.addEventListener('pointercancel', () => { dragging = false }, { signal })
  document.addEventListener('selectionchange', () => selection(), { signal })
  shell.addEventListener('pointerleave', cancel, { signal })
  host.addEventListener('scroll', cancel, { signal, capture: true })
  host.addEventListener('focusout', e => {
    if (!layer.value?.contains(e.relatedTarget as Node)) cancel()
  }, { signal })
  window.addEventListener('blur', cancel, { signal })
  window.addEventListener('resize', cancel, { signal })
  window.addEventListener('storage', e => {
    if (e.key === preferenceSignal) {
      cancel()
      void user.fetchProfile(true).catch(() => undefined)
    }
  }, { signal })
})
onBeforeUnmount(() => { events.abort(); resize.disconnect(); cancel() })
defineExpose({ cancel })
</script>

<template>
  <div ref="layer" class="companion" @mousedown.prevent>
    <div v-if="suggestion" ref="ghost" class="ghost" :class="{ inline: ghostStyle.textIndent != null }"
      :style="ghostStyle" role="status"><span @pointerenter="ghostMenu" @pointerleave="leaveBar">{{ suggestion }}</span></div>
    <div v-if="menu" ref="bar" class="quick" :class="{ icon: menu === 'icon' }" :style="barStyle"
      role="toolbar" aria-label="AI 伴写" @pointerenter="enterBar" @pointerleave="leaveBar">
      <button v-for="(label, key, index) in options[menu]" :key="key" type="button" tabindex="-1"
        :class="{ active: keyboardIndex === index }" :title="menu === 'icon' ? 'AI 伴写 · Alt + /' : label"
        @click="run(key)">{{ label }}</button>
    </div>
  </div>
</template>

<style scoped>
.companion { position: absolute; inset: 0; z-index: 12; pointer-events: none; user-select: none; }
.quick, .ghost {
  position: absolute; pointer-events: auto; background: var(--paper-raised); color: var(--ink);
  border: 1px solid var(--paper-line); box-shadow: 0 4px 16px #44250e1c; border-radius: 10px;
  box-sizing: border-box; max-width: 100%;
}
.quick { display: flex; align-items: center; flex-wrap: wrap; padding: 3px; gap: 1px; }
.quick button {
  padding: 0 9px; height: 30px; font-size: 13px; color: inherit; background: transparent;
  border: 0; border-radius: 7px; cursor: pointer; white-space: nowrap;
}
.quick button:is(:hover,.active), .quick.icon { background: var(--brand-soft); color: var(--brand-text); }
.quick.icon { padding: 0; border-radius: 50%; background: var(--paper-raised); }
.icon button { width: 28px; height: 28px; font-size: 17px; padding: 0; }
.ghost {
  color: var(--ink-3); padding: 7px 12px; font-size: var(--editor-font-size); font-family: var(--editor-font-family); line-height: 1.6;
  max-width: min(360px, 96%); overflow-wrap: anywhere; white-space: pre-wrap;
}
.ghost span { pointer-events: auto; }
.ghost.inline {
  pointer-events: none; padding: 0; border: 0; background: transparent; box-shadow: none;
  font-family: var(--editor-font-family, var(--font-sans));
  color: color-mix(in srgb, var(--ink) 53%, transparent); max-width: none;
}
</style>
