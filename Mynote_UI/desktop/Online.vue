<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { diffChars } from 'diff'
import AiPanel from '../src/components/notes/AiPanel.vue'
import { aiApi } from '../src/api'
import { streamChat } from './bridge'
import type { AiStatus, NoteType, RewritePreview } from '../src/api/types'
import type { Anchor, Proposal } from './review'
const props = defineProps<{
  anchor?: Anchor
  cloudId?: number
  type?: NoteType
  extension?: number
  action?: string
  instruction?: string
  pending: boolean
}>()
const emit = defineEmits<{ apply: [anchor: Anchor, p: Proposal]; models: [] }>()
const panel = ref<InstanceType<typeof AiPanel>>(),
  state = ref<AiStatus>(),
  issue = ref(''),
  proposal = ref<Proposal>()
const question = ref(''),
  answer = ref(''),
  sending = ref(false)
let task: AbortController | undefined
let sid: number | undefined
const changes = computed(
  () =>
    proposal.value &&
    diffChars(proposal.value.original || '', proposal.value.text, { timeout: 150, maxEditLength: 2000 }),
)
function rewrite(p: RewritePreview) {
  proposal.value = { original: p.original, text: p.revised }
}
function stop() {
  task?.abort()
}
async function ask() {
  if (sending.value || !question.value.trim()) return
  task = new AbortController()
  issue.value = answer.value = ''
  sending.value = true
  try {
    const res = await streamChat(
      { question: question.value, sessionId: sid },
      (s) => (answer.value += s),
      task.signal,
    )
    sid = res.sessionId
  } catch (e) {
    issue.value = String(e)
  } finally {
    sending.value = false
  }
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
    <template v-if="cloudId && anchor">
      <small
        >云端笔记 #{{ cloudId }} · 选中 {{ anchor.selection.length }} 字 ·
        {{ pending ? '本机改动尚未同步，云端上下文可能较旧' : '使用云端正文' }}
      </small>
      <AiPanel
        v-if="state"
        ref="panel"
        :note-id="cloudId"
        :selection="anchor.selection"
        :configured="state.configured"
        :provider-name="state.providerName"
        :model="state.model"
        :note-type="type"
        :testing-extension="extension"
        :quick-open="true"
        :pending-save="pending"
        :reviewing="!!proposal"
        @open-settings="emit('models')"
        @insert="(text) => (proposal = { text })"
        @rewrite="rewrite"
      />
      <div v-if="proposal" class="review">
        <h3>
          {{ proposal.original === undefined ? '追加到文末' : '替换原选区' }} · 本机版本 {{ anchor.rev }}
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
        <button class="btn btn--primary" @click="emit('apply', anchor, proposal)">确认写入本机</button>
      </div>
    </template>
    <template v-else>
      <h2>独立提问</h2>
      <p>未关联云端笔记时仅发送问题。关联笔记后可使用选区改写、历史和插件。</p>
      <button class="btn" @click="emit('models')">配置模型</button>
      <textarea class="field" v-model="question" rows="4" maxlength="2000" placeholder="输入问题" />
      <button class="btn" v-if="sending" @click="stop">停止</button>
      <button class="btn btn--primary" v-else :disabled="!question.trim()" @click="ask">
        {{ sid ? '继续对话' : '发送问题' }}
      </button>
      <pre>{{ answer }}</pre>
    </template>
  </div>
</template>
<style scoped>
.writer {
  height: 72vh;
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 10px;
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
