<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import SpecEditor from './SpecEditor.vue'
import { blank, example, migrate, flowMarker, type Spec } from '@/api/composition'
import PluginImport from '@/components/PluginImport.vue'
import { aiToolApi } from '@/api'
import { getCode } from '@/api/http'
import type { AiToolDetail } from '@/api/types'
import { kindOfAiPlugin } from './pluginKinds'

const props = withDefaults(
  defineProps<{
    open: boolean
    editing: AiToolDetail | null
    kind: 'prompt' | 'xw'
    startWithImport?: boolean
  }>(),
  { startWithImport: false },
)
const emit = defineEmits<{ close: []; saved: [kind: 'prompt' | 'xw'] }>()

type FeedbackKind = 'ok' | 'err' | 'info'
const feedback = ref<{ kind: FeedbackKind; text: string } | null>(null)
let feedbackTimer: ReturnType<typeof setTimeout> | undefined

function say(kind: FeedbackKind, text: string, holdMs = 5200) {
  if (feedbackTimer) clearTimeout(feedbackTimer)
  feedback.value = { kind, text }
  feedbackTimer = setTimeout(() => {
    feedback.value = null
  }, holdMs)
}

onBeforeUnmount(() => {
  if (feedbackTimer) clearTimeout(feedbackTimer)
})

function explain(error: unknown): string {
  const code = getCode(error)
  const raw = error instanceof Error && error.message ? error.message : ''
  if (code === 1005) return raw || '填写的值超出了允许范围'
  if (code === 400) return raw || '参数校验没有通过，请检查表单'
  return raw || '操作没有成功，请稍后重试'
}

interface ToolForm {
  id?: number
  spec: Spec
  forkOf?: number
  toolId: string
  name: string
  description: string
  systemPrompt: string
  userTemplate: string
  insertable: boolean
}

const emptyForm = (): ToolForm => ({
  toolId: '',
  name: props.kind==='xw'?'整理读书摘录':'',
  description: '',
  systemPrompt: props.kind === 'xw' ? flowMarker : '',
  spec:props.kind==='xw'?example():blank(),
  forkOf:undefined,
  userTemplate: '{{selected}}',
  insertable: true,
})

const form = reactive<ToolForm>(emptyForm())
const importOpen = ref(false)
const importJson = ref('')
const saving = ref(false)
const isEditing = computed(() => form.id != null && props.editing != null)

const PROMPT_EXAMPLE_JSON = `{
  "toolId": "poetry-check",
  "name": "格律检查",
  "description": "检查选中诗句的平仄与押韵，指出问题并给出改法",
  "systemPrompt": "你是古典诗词格律专家。只检查平仄、押韵与对仗，不评价意境，不擅自改诗。发现不合律的地方，要指出具体字句并给出修改建议。",
  "userTemplate": "请检查下面这段文字的格律：{{selection}}",
  "insertable": true
}`

const XW_EXAMPLE_JSON = `{
  "toolId": "xw-agenda",
  "name": "会议行动清单",
  "description": "提取未完成任务，去重并保留前十项",
  "systemPrompt": "#!xw/1\\ntasks\\ntrim\\nunique\\ntake 10\\nheading ## 行动清单",
  "insertable": true
}`

const exampleJson = computed(() => (props.kind === 'xw' ? XW_EXAMPLE_JSON : PROMPT_EXAMPLE_JSON))

const legacy=ref('')
function adapt(force=false) {
  legacy.value=form.spec.original??''
  if(form.systemPrompt.trimStart().startsWith('#!xw/')) {
    legacy.value=form.systemPrompt
    const converted=migrate(legacy.value)
    if(converted && props.editing && !sessionStorage.getItem('workflow-intro:'+props.editing.id)){
      say('info','原 XW/1 脚本已归入快捷工作流。你可以查看每一步，原脚本仍然保留。')
      sessionStorage.setItem('workflow-intro:'+props.editing.id,'1')
    }
    if(!force && converted?.steps.some(s=>['builtin-knowledge','builtin-references'].includes(s.target?.pluginId??''))){
      say('info','原脚本继续使用旧结果。展开兼容模式可手动转换，转换后文献和背景知识步骤只提供标题。')
      return
    }
    if(converted) {
      form.spec=converted
      form.systemPrompt=flowMarker
    }
  }
}
function reset() {
  legacy.value=''
  Object.assign(form,emptyForm())
  feedback.value = null
  importJson.value = ''
  importOpen.value = Boolean(props.startWithImport)
  if (props.editing) {
    Object.assign(form, {
      id: props.editing.marketId?undefined:props.editing.id,
      forkOf: props.editing.marketId?props.editing.id:undefined,
      spec:JSON.parse(JSON.stringify(props.editing.spec??blank())),
      toolId: props.editing.marketId?'':props.editing.toolId,
      name: props.editing.name,
      description: props.editing.description ?? '',
      systemPrompt: props.editing.systemPrompt ?? '',
      userTemplate: props.editing.userTemplate ?? '{{note}}{{selection}}',
      insertable: props.editing.insertable ?? true,
    })
    adapt()
  } else {
    Object.assign(form, emptyForm())
    delete (form as { id?: number }).id
  }
}

watch(
  () => props.open,
  (open) => {
    if (open) reset()
  },
  { immediate: true },
)

function close() {
  if (saving.value) return
  emit('close')
}

function fillExample() {
  importJson.value = exampleJson.value
}

function applyImport() {
  const raw = importJson.value.trim()
  if (!raw) {
    say('err', '先粘贴插件 JSON 或旧版 XW/1 原文')
    return
  }
  try {
    const parsed = (raw.startsWith('#!xw/') ? {systemPrompt:raw,name:'导入的快捷工作流'} : JSON.parse(raw)) as Partial<ToolForm> & { id?: number }
    if(parsed.spec) {
      const spec={...blank(),...parsed.spec}
      if(spec.version!==1 || ![spec.inputs,spec.outputs,spec.steps].every(a=>Array.isArray(a)&&a.every(v=>v&&typeof v==='object'))
        || !spec.variables || typeof spec.variables!=='object'||Object.values(spec.variables).some(v=>!v?.target)
        || spec.steps.some(s=>!s.bind||!s.stepId||!s.op))throw Error('定义无效')
      parsed.spec=spec
    }
    Object.assign(form, emptyForm(), {
      spec: parsed.spec??blank(),
      toolId: String(parsed.toolId ?? ''),
      name: String(parsed.name ?? ''),
      description: String(parsed.description ?? ''),
      systemPrompt: String(parsed.systemPrompt ?? ''),
      userTemplate: String(parsed.userTemplate ?? '{{note}}{{selection}}'),
      insertable: parsed.insertable !== false,
    })
    delete (form as { id?: number }).id
    adapt()
    importOpen.value = false
    importJson.value = ''
    if(!legacy.value) say('info', '已解析插件，请核对后保存')
  } catch {
    say('err', 'JSON 格式不对，请检查引号与逗号')
  }
}

function onImported(item: AiToolDetail) {
  importJson.value = JSON.stringify(item)
  applyImport()
}

function validate(): string | null {
  if (!form.toolId.trim()) form.toolId='tool-'+Math.random().toString(36).slice(2,12)
  if (!/^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$/.test(form.toolId.trim())) {
    return '插件标识只能由字母、数字、下划线、中划线组成（1~64 位，首字符为字母或数字）'
  }
  if (!form.name.trim()) return '请填写插件名称'
  if (kindOfAiPlugin(form.systemPrompt)==='prompt' && !form.userTemplate.trim()) return '请输入用户模板'
  if (!form.systemPrompt.trim()) return props.kind === 'xw' ? '请选择工作流步骤' : '请填写系统提示词'
  return null
}

async function save() {
  if (saving.value) return
  const problem = validate()
  if (problem) {
    say('err', problem)
    return
  }
  saving.value = true
  const payload: AiToolDetail = {
    toolId: form.toolId.trim(),
    name: form.name.trim(),
    description: form.description.trim() || undefined,
    renderType: 'text',
    systemPrompt: form.systemPrompt,
    userTemplate: kindOfAiPlugin(form.systemPrompt)==='prompt'?form.userTemplate:undefined,
    forkOf:form.forkOf,
    spec:form.spec,
    insertable: form.insertable,
  }
  try {
    if (form.id != null) await aiToolApi.update(form.id, payload)
    else await aiToolApi.create(payload)
    say('ok', form.id != null ? '插件已更新' : '插件已新增')
    emit('saved', kindOfAiPlugin(form.systemPrompt))
  } catch (error) {
    say('err', '保存失败：' + explain(error))
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div v-if="open" class="overlay" @click.self="close">
    <div class="dialog card anim-pop" role="dialog" aria-modal="true" :aria-label="isEditing ? '编辑插件' : '新增插件'">
      <button class="dialog__close" type="button" aria-label="关闭" :disabled="saving" @click="close">×</button>
      <h2 class="dialog__title">{{ isEditing ? '编辑' : form.forkOf ? '另存为' : '创建' }}{{kind==='xw'?'快捷工作流':'提示词'}}</h2>

      <div v-if="feedback" class="fb" :class="`fb--${feedback.kind}`" role="status">{{ feedback.text }}</div>

      <details class="advanced" :open="startWithImport"><summary>导入 JSON 或旧版 XW/1</summary>
      <PluginImport :kind="kind" @load="onImported" />

      <div class="import-line">
        <button type="button" class="btn btn--sm" @click="importOpen = !importOpen">粘贴 JSON 导入</button>
        <span class="muted tiny">或直接填写下面的表单</span>
      </div>
      <div v-if="importOpen" class="import-box">
        <div class="import-box__head">
          <p class="import-box__title">粘贴插件 JSON 或旧版 XW/1 原文</p>
          <button type="button" class="btn btn--sm" @click="fillExample">填入示例</button>
        </div>
        <textarea v-model="importJson" class="field import-area" spellcheck="false" placeholder="把插件描述粘贴到这里，或点右上角「填入示例」先看一个完整例子"></textarea>
        <div class="import-actions">
          <button type="button" class="btn btn--ghost" @click="importOpen = false">取消</button>
          <button type="button" class="btn" @click="applyImport">解析并填入表单</button>
        </div>
      </div>

      </details>
      <form class="form" @submit.prevent="save">
        <div class="form-grid">
          <label class="field-row">
            <span class="field-row__label">名称</span>
            <input v-model="form.name" class="field" type="text" maxlength="100" :placeholder="kind==='xw'?'如 整理读书摘录':'如 提炼观点'" />
          </label>
          <label class="field-row field-row--full">
            <span class="field-row__label">说明（可选）</span>
            <input v-model="form.description" class="field" type="text" maxlength="500" placeholder="一句话说明这个插件做什么" />
          </label>
          <label v-if="kindOfAiPlugin(form.systemPrompt)==='prompt'" class="field-row">
            <span class="field-row__label">系统提示词</span>
            <textarea v-model="form.systemPrompt" class="field prompt-area" placeholder="定义角色和要求，例如仅从传入的摘录中提炼观点"></textarea>
          </label>
          <details v-if="legacy" class="import-box">
            <summary>{{form.systemPrompt===flowMarker?'已转换为快捷工作流 · 查看旧版原文':'兼容模式 · 保留 XW/1 原执行路径'}}</summary>
            <p v-if="form.systemPrompt!==flowMarker&&migrate(legacy)" class="muted">转换后，文献和背景知识步骤只提供标题。需要旧版详情时请保留兼容模式。</p>
            <pre style="white-space:pre-wrap">{{legacy}}</pre>
            <button v-if="form.systemPrompt===flowMarker" type="button" class="btn btn--sm" @click="form.systemPrompt=legacy;form.spec=blank()">回退到原脚本</button>
            <button v-else-if="migrate(legacy)" type="button" class="btn btn--sm" @click="adapt(true)">转换为步骤</button>
          </details>
          <SpecEditor v-if="!legacy||form.systemPrompt===flowMarker" v-model="form.spec" v-model:template="form.userTemplate"
            :flow="form.systemPrompt===flowMarker" :self="editing?.pluginId"/>
          <details class="advanced"><summary>高级设置 · 运行标识</summary>
          <label class="field-row">
            <span class="field-row__label">插件标识</span>
            <input v-model="form.toolId" class="field" type="text" spellcheck="false" placeholder="留空自动生成" :disabled="form.id != null" />
          </label>
          </details>
          <label class="toggle-line">
            <input v-model="form.insertable" type="checkbox" />
            <span>结果可一键插入正文</span>
          </label>
        </div>
        <div class="foot">
          <button type="button" class="btn btn--ghost" :disabled="saving" @click="close">取消</button>
          <button type="submit" class="btn btn--primary" :disabled="saving">
            {{ saving ? '保存中…' : '保存' }}
          </button>
        </div>
      </form>
    </div>
  </div>
</template>

<style scoped>
.dialog{overscroll-behavior:contain}
.foot{position:sticky;bottom:calc(-1 * clamp(12px, 3vw, var(--sp-5)));background:var(--paper-surface);padding-block:12px;border-top:1px solid var(--paper-line-soft)}

.advanced{margin-top:10px}.advanced summary{cursor:pointer;color:var(--brand-text);margin-bottom:8px}.form-grid>*{min-width:0}.fb{position:sticky;top:0;z-index:2}
.overlay {
  position: fixed;
  inset: 0;
  z-index: 75;
  display: grid;
  place-items: center;
  padding: var(--sp-4);
  background: color-mix(in srgb, #2b1a12 34%, transparent);
  backdrop-filter: blur(2px);
}

.dialog {
  position: relative;
  width: min(760px, 100%);
  max-height: 90vh;
  overflow-y: auto;
  padding: clamp(12px, 3vw, var(--sp-5));
  overflow-wrap: anywhere;
  font-size: 13px;
}

.dialog__close {
  position: absolute;
  top: var(--sp-3);
  right: var(--sp-3);
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: var(--r-md);
  background: transparent;
  color: var(--ink-3);
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}

.dialog__close:hover {
  background: var(--brand-soft);
  color: var(--brand-text);
}

.dialog__title {
  font-size: 18px;
  padding-right: 32px;
}

.dialog__sub {
  margin-top: 2px;
  font-size: 12.5px;
  line-height: 1.7;
}

.fb {
  margin-top: var(--sp-3);
  padding: 9px 12px;
  border-radius: var(--r-md);
  border: 1px solid transparent;
  line-height: 1.6;
}

.fb--ok {
  background: color-mix(in srgb, var(--ok) 12%, var(--paper-surface));
  border-color: color-mix(in srgb, var(--ok) 38%, transparent);
  color: color-mix(in srgb, var(--ok) 70%, var(--ink));
}

.fb--err {
  background: color-mix(in srgb, var(--danger) 10%, var(--paper-surface));
  border-color: color-mix(in srgb, var(--danger) 36%, transparent);
  color: color-mix(in srgb, var(--danger) 72%, var(--ink));
}

.fb--info {
  background: var(--brand-soft);
  border-color: var(--brand-line);
  color: var(--brand-text);
}

.import-line {
  margin-top: var(--sp-3);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}

.import-box {
  margin-top: var(--sp-2);
  display: grid;
  gap: var(--sp-2);
  padding: var(--sp-3);
  border: 1px dashed var(--brand-line);
  border-radius: var(--r-md);
  background: var(--paper-muted);
}

.import-box__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
}

.import-box__title {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-2);
}

.import-area {
  min-height: 120px;
  height: auto;
  font-family: var(--font-mono);
  font-size: 12px;
}

.import-actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--sp-2);
}

.form {
  margin-top: var(--sp-4);
  display: grid;
  grid-template-columns:minmax(0,1fr);
  gap: var(--sp-3);
}

.form-grid {
  display: grid;
  grid-template-columns:minmax(0,1fr);
  gap: var(--sp-3);
}

.field-row {
  display: grid;
  gap: 6px;
}

.field-row__label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-2);
}

.field-row__hint {
  font-size: 12px;
  line-height: 1.6;
}

.prompt-area {
  min-height: 120px;
  height: auto;
  font-family: var(--font-mono);
  font-size: 12.5px;
  line-height: 1.7;
  resize: vertical;
}

.toggle-line {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--ink-2);
  cursor: pointer;
}

.toggle-line input {
  accent-color: var(--brand-base);
}

.foot {
  display: flex;
  justify-content: flex-end;
  gap: var(--sp-2);
}

.tiny {
  font-size: 12px;
  line-height: 1.6;
}
</style>
