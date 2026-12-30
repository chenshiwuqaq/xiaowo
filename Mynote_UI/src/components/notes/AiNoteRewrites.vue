<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef } from 'vue'
import { ElDialog, ElMessage } from 'element-plus'
import { diffChars } from 'diff'
import { aiApi } from '@/api'
import type { NoteScope, PreparedNote, RewritePreview } from '@/api/types'
import { source } from './noteSources'

const props = defineProps<{
  scope: NoteScope
  prepare: (label: string, rewrite: boolean) => Promise<PreparedNote[]>
  busy: boolean
}>()
const emit = defineEmits<{ busy: [value: boolean]; applied: [uid: string, revision: string] }>()
const labels = { polish: '润色', expand: '扩写', shrink: '缩写' }
type Review = { note: PreparedNote; preview?: RewritePreview; error?: string; state?: '已写回' | '已跳过' }
const action = ref<keyof typeof labels>('polish')
const instruction = ref('')
const reviews = ref<Review[]>([])
const current = ref<Review>()
const dialog = ref(false)
const progress = ref('')
const issue = ref('')
const writing = ref(false)
const controller = shallowRef<AbortController>()
const busy = computed(() => !!controller.value || writing.value || props.busy)
const changes = computed(() => {
  const p = current.value?.preview
  return p && diffChars(p.original, p.revised, { timeout: 150, maxEditLength: 2000 })
})

const label = (n: PreparedNote) => n.title || '无标题笔记'
function stop() {
  controller.value?.abort()
  controller.value = undefined
  progress.value = ''
  emit('busy', false)
}
onBeforeUnmount(stop)

async function run(mode: keyof typeof labels) {
  if (busy.value) return
  const task = new AbortController()
  controller.value = task
  emit('busy', true)
  issue.value = ''
  progress.value = '正在核对笔记…'
  const prompt = instruction.value.trim()
  try {
    const notes = await props.prepare('逐篇' + labels[mode] + '，每篇单独请求。' + prompt, true)
    if (task.signal.aborted) return
    action.value = mode
    reviews.value = []
    for (const n of notes) {
      if (task.signal.aborted) break
      progress.value = '正在' + labels[mode] + ' ' + (reviews.value.length + 1) + ' / ' + notes.length
      try {
        if (n.content !== undefined && !n.content.trim()) throw Error('这篇笔记没有正文')
        const preview = await aiApi.notes({ action: mode, sources: [source(n)], instruction: prompt, history: [] }, task.signal)
        if (!task.signal.aborted) reviews.value.push({ note: n, preview })
      } catch (e) {
        if (!task.signal.aborted) reviews.value.push({ note: n, error: e instanceof Error ? e.message : String(e) })
      }
    }
  } catch (e) {
    if (!task.signal.aborted && e instanceof Error) issue.value = e.message
  } finally {
    if (controller.value === task) stop()
  }
}
defineExpose({ run })
function inspect(row: Review) {
  current.value = row
  dialog.value = true
}
async function apply() {
  const row = current.value
  if (!row?.preview || row.state || busy.value) return
  writing.value = true
  emit('busy', true)
  try {
    const revision = await props.scope.apply(row.note, row.preview)
    row.state = '已写回'
    emit('applied', row.note.uid, revision)
    dialog.value = false
    ElMessage.success('已写回《' + label(row.note) + '》')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : String(e))
  } finally {
    writing.value = false
    emit('busy', false)
  }
}

</script>

<template>
  <section class="ai__section">
    <p class="muted">逐篇改写 · 查看差异后确认写回</p>
    <input v-model="instruction" class="field" :disabled="busy" maxlength="2000" placeholder="改写要求（可选）" />
    <div class="buttons">
      <button v-for="(name, key) in labels" :key="key" class="btn btn--sm" :disabled="busy" @click="run(key)">{{ name }}</button>
    </div>
    <p v-if="issue" role="alert">{{ issue }}</p>
    <div v-if="controller" class="buttons">
      <small role="status">{{ progress }}</small>
      <button class="btn btn--sm" @click="stop">停止</button>
    </div>
      <div v-for="(row, i) in reviews" :key="row.note.uid" class="review-row">
        <span>[{{ i + 1 }}] {{ label(row.note) }}</span>
        <small v-if="row.error" role="alert">{{ row.error }}</small>
        <small v-else-if="row.state">{{ row.state }}</small>
        <small v-else-if="row.preview?.original === row.preview?.revised">无改动</small>
        <button v-else type="button" class="btn btn--sm" @click="inspect(row)">查看差异</button>
      </div>
    <ElDialog v-model="dialog" append-to-body width="min(720px, 92vw)" top="8vh"
      :title="current ? labels[action] + '预览 · ' + label(current.note) : ''" :show-close="!writing"
      :close-on-click-modal="false" :close-on-press-escape="!writing">
      <template v-if="current?.preview">
        <div class="diff">
          <pre v-if="changes"><span v-for="(c, i) in changes" :key="i" :class="{ removed: c.removed, added: c.added }">{{ c.value }}</span></pre>
          <template v-else>
            <strong>原文</strong><pre>{{ current.preview.original }}</pre>
            <strong>改写后</strong><pre>{{ current.preview.revised }}</pre>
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
.ai__section { display: grid; gap: 8px; font-size: 12px; }
.buttons, .review-row { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
.review-row { justify-content: space-between; overflow-wrap: anywhere; }
.diff pre { white-space: pre-wrap; overflow-wrap: anywhere; user-select: text; font: inherit; }
.diff { max-height: 57vh; overflow-y: auto; line-height: 1.85; }
.removed { text-decoration: line-through; background: #d55b5140; }
.added { background: #36ac6540; }
[role=alert] { color: var(--danger); }
</style>
