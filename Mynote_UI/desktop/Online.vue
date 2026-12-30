<script setup lang="ts">
import { watch, ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { diffChars } from 'diff'
import AiPanel from '../src/components/notes/AiPanel.vue'
import { aiApi } from '../src/api'
import { outgoing, streamChat } from './bridge'
import type { AiStatus, NoteScope, NoteType, RewritePreview } from '../src/api/types'
import type { Anchor, Proposal } from './review'
const props = defineProps<{
  noteScope: NoteScope
  anchor?: Anchor
  cloudId?: number
  type?: NoteType
  extension?: number
  action?: string
  instruction?: string
  pending: boolean
}>()
const emit = defineEmits<{ apply: [anchor: Anchor, p: Proposal]; models: []; close: []; capture: [] }>()
const panel = ref<InstanceType<typeof AiPanel>>(),
  state = ref<AiStatus>(),
  issue = ref(''),
  proposal = ref<Proposal>()
const originalAnchor = ref<Anchor>()
let task: AbortController | undefined
async function draftAction(label: string, instruction?: string) {
  const selection = props.anchor?.selection.trim()
  if (!selection && !instruction) throw Error('请先选中要交给助手的文字')
  const question = '请根据以下文字完成' + label + '，只输出处理后的正文。\n' + (instruction || selection)
  if (question.length > 2000) throw Error('请缩短选区，连同指令最多 2000 字')
  const controller = (task = new AbortController())
  try {
    const result = await streamChat({ question }, () => {}, controller.signal)
    if (!result.text.trim()) throw Error('未收到改写结果')
    return result.text
  } finally {
    if (task === controller) task = undefined
  }
}
watch(
  () => props.anchor,
  () => {
    if (props.action && !proposal.value) panel.value?.quickAction(props.action, props.instruction)
  },
)
const changes = computed(
  () =>
    proposal.value &&
    diffChars(proposal.value.original || '', proposal.value.text, { timeout: 150, maxEditLength: 2000 }),
)
function rewrite(p: RewritePreview) {
  proposal.value = { original: p.original, text: p.revised }
}
function stop() {
  outgoing.value?.decide(false)
  task?.abort()
}
async function copy() {
  try {
    await navigator.clipboard.writeText(proposal.value!.text)
    issue.value = '已复制'
  } catch {
    issue.value = '请在预览中手动复制'
  }
}
onBeforeUnmount(stop)
onMounted(async () => {
  try {
    state.value = await aiApi.status()
    await nextTick()
    if (props.action) panel.value?.quickAction(props.action, props.instruction)
  } catch (e) {
    issue.value = String(e)
  }
})
</script>
<template>
  <div class="shared writer">
    <p v-if="issue" role="status">{{ issue }}</p>
    <div class="writer-bar">
      <button class="btn btn--sm" @click="emit('models')">模型配置</button>
      <button v-if="anchor" class="btn btn--sm" @mousedown.prevent @click="emit('capture')">更新选区</button>
      <button class="btn btn--sm" @click="emit('close')" aria-label="关闭 AI 助手">关闭</button>
    </div>
    <small v-if="!anchor">先打开笔记即可插入回答，或选中文字进行改写。</small>
    <small v-else
      >已选 {{ anchor.selection.length }} 字 ·
      {{
        cloudId
          ? pending
            ? '本机改动尚未同步'
            : '已关联云端正文'
          : '单篇改写会保留在对话记录中'
      }}</small
    >
    <section v-if="outgoing" class="outgoing">
      <strong>确认发送给服务？</strong>
      <pre>{{ outgoing.text }}</pre>
      <button class="btn btn--sm" @click="outgoing.decide(false)">取消</button>
      <button class="btn btn--primary btn--sm" @click="outgoing.decide(true)">确认发送</button>
    </section>
    <AiPanel
      v-if="state"
      ref="panel"
      :note-scope="noteScope"
      :note-id="cloudId ?? null"
      :draft-action="draftAction"
      :selection="anchor?.selection || ''"
      :configured="state.configured"
      :provider-name="state.providerName"
      :model="state.model"
      :note-type="type"
      :testing-extension="extension"
      :quick-open="true"
      :pending-save="pending"
      :reviewing="!!proposal"
      @open-settings="emit('models')"
      @rewrite-start="originalAnchor = anchor"
      @insert="
        (text) => {
          originalAnchor = anchor
          proposal = { text }
        }
      "
      @rewrite="rewrite"
    />
    <div v-if="proposal" class="review">
      <h3>
        {{ proposal.original === undefined ? '追加到文末' : '替换原选区' }}
      </h3>
      <pre
        v-if="changes"
      ><span v-for="(c,i) in changes" :key="i" :class="{removed:c.removed,added:c.added}">{{c.value}}</span></pre>
      <template v-else>
        <pre>{{ proposal.original }}</pre>
        <pre>{{ proposal.text }}</pre>
      </template>
      <p role="status">{{ issue }}</p>
      <button class="btn" @click="proposal = undefined">取消</button>
      <button class="btn" @click="copy">复制结果</button>
      <button v-if="originalAnchor" class="btn btn--primary" @click="emit('apply', originalAnchor, proposal)">
        确认写入本机
      </button>
    </div>
  </div>
</template>
<style scoped>
.writer {
  min-height: 0;
  min-width: 0;
  padding: 14px 12px;
  background: var(--paper-surface);
  border-left: 1px solid var(--paper-line);
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.outgoing {
  padding: 14px;
  background: var(--brand-soft);
  border-radius: 12px;
  max-height: 58%;
  overflow: auto;
  flex: none;
}
.outgoing pre {
  max-height: 24vh;
  overflow: auto;
  font: inherit;
  margin-block: 10px;
}
.outgoing button {
  margin-right: 8px;
}
.writer-bar {
  display: flex;
  gap: 6px;
}
.writer-bar button:last-child {
  margin-left: auto;
}
.writer small {
  color: var(--ink-3);
}
.writer :deep(.ai__layout) {
  flex-direction: column;
}
.writer :deep(.ai__nav) {
  order: -1;
  flex-direction: row;
  width: auto;
  padding: 4px;
  gap: 6px;
  border: 0;
}
.writer :deep(.ai__nav-item) {
  flex: 1;
  padding: 9px;
  font-size: 14px;
  min-height: 0;
}
.writer :deep(.ai__main) {
  padding: 6px;
}
.writer > .ai {
  flex: 1;
  overflow: hidden;
}
.review {
  position: absolute;
  inset: 0;
  z-index: 5;
  background: var(--paper-surface);
  padding: 18px;
  overflow: auto;
}
pre {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  user-select: text;
}
.removed {
  background: #c3444430;
  text-decoration: line-through;
}
.added {
  background: #39ac7040;
}
</style>
