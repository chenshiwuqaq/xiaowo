<script setup lang="ts">
import AppSelect from '@/components/common/AppSelect.vue'
import { computed, ref } from 'vue'
import type { ToolSchema, ToolField } from '@/api/extensions'

const props = defineProps<{ schema?: ToolSchema; busy: boolean; label: string; scoped?: boolean }>()
const emit = defineEmits<{ run: [args: Record<string, unknown>, contextField?: string] }>()
const fields = computed(() => Object.entries(props.schema?.properties ?? {}))
const textFields = computed(() => fields.value.filter(([, f]) => f.type === 'string' && !f.enum))
const contextField = ref(props.scoped ? textFields.value.find(([name]) =>
  /^(text|content|markdown|selection|selected|document)$/i.test(name))?.[0] ?? '' : '')
const bound = computed(() => props.scoped && !rawMode.value ? contextField.value : '')
const rawMode = ref(!fields.value.length && props.schema?.additionalProperties === true)
const raw = ref('{}')
const issue = ref('')

function fieldOptions(field: ToolField) {
  const choices = field.enum ?? (field.type === 'null' ? [null] : [true, false])
  return [
    { value: '', label: '请选择' },
    ...choices.map(option => ({
      value: JSON.stringify(option),
      label: option === true ? '是' : option === false ? '否' : String(option),
    })),
  ]
}

function defaultValue(field: ToolField) {
  if (field.default === undefined) return ''
  if (field.enum) return JSON.stringify(field.default)
  return typeof field.default === 'string' ? field.default : JSON.stringify(field.default)
}

const values = ref(fields.value.map(([, field]) => defaultValue(field)))
const required = (name: string) => !!props.schema?.required?.includes(name)
const jsonField = (field: ToolField) => field.type === 'object' || field.type === 'array'

function parseValue(label: string, field: ToolField, value: string) {
  if (field.enum || field.type === 'boolean' || field.type === 'null' || jsonField(field)) {
    try {
      const parsed = JSON.parse(value)
      if (field.type === 'array' && !Array.isArray(parsed)) throw Error()
      if (field.type === 'object' && (!parsed || typeof parsed !== 'object' || Array.isArray(parsed))) throw Error()
      return parsed
    } catch {
      throw Error(label + ' 需要符合类型的 JSON')
    }
  }
  if (field.type === 'number' || field.type === 'integer') {
    const n = Number(value)
    if (!Number.isFinite(n) || (field.type === 'integer' && !Number.isInteger(n))) throw Error(label + ' 数值无效')
    return n
  }
  return value
}

function submit() {
  issue.value = ''
  if (props.busy) return
  try {
    let args: Record<string, unknown>
    if (rawMode.value) {
      args = JSON.parse(raw.value)
      if (!args || typeof args !== 'object' || Array.isArray(args)) throw Error('参数需要一个 JSON 对象')
    } else {
      args = Object.create(null)
      fields.value.forEach(([key, field], i) => {
        if (key === bound.value) return
        const val = values.value[i]
        if (val !== undefined && val !== '') args[key] = parseValue(key, field, String(val))
      })
    }
    for (const key of props.schema?.required ?? []) {
      if (key !== bound.value && !Object.hasOwn(args, key)) throw Error('请填写 ' + key)
    }
    emit('run', args, bound.value || undefined)
  } catch (error) {
    issue.value = error instanceof SyntaxError ? '参数 JSON 格式有误' : (error as Error).message
  }
}
</script>

<template>
  <form class="args" @submit.prevent="submit">
    <label v-if="rawMode">
      JSON 参数
      <textarea v-model="raw" class="field" rows="4" spellcheck="false" required />
    </label>
    <template v-else>
      <label v-if="scoped && textFields.length">
        用勾选的笔记填入
        <AppSelect v-model="contextField" aria-label="接收勾选笔记的文本参数" :disabled="busy"
          :options="[{ value: '', label: '手动填写' }, ...textFields.map(([value, f]) => ({ value, label: f.title || value }))]" />
      </label>
      <label v-for="([name, field], i) in fields" :key="name" v-show="bound !== name">
        {{ field.title || name }}{{ required(name) ? ' *' : '' }}
        <small v-if="field.description" class="muted">{{ field.description }}</small>
        <AppSelect v-if="field.enum || field.type === 'boolean' || field.type === 'null'"
          v-model="values[i]" :aria-label="field.title || name" :required="required(name)"
          :options="fieldOptions(field)" />
        <input v-else-if="field.type === 'integer' || field.type === 'number'" v-model="values[i]" type="number" class="field"
          :step="field.type === 'integer' ? 1 : 'any'" :required="required(name)" :min="field.minimum" :max="field.maximum" />
        <textarea v-else v-model="values[i]" :required="required(name) && bound !== name" class="field" rows="2"
          :placeholder="jsonField(field) ? 'JSON ' + (field.type === 'array' ? '数组' : '对象') : name" />
      </label>
    </template>
    <p v-if="issue" role="alert">{{ issue }}</p>
    <div class="row">
      <button class="btn btn--sm btn--primary" :disabled="busy">{{ label }}</button>
      <button type="button" class="btn btn--sm btn--ghost" @click="rawMode = !rawMode; issue = ''">
        {{ rawMode ? '返回表单' : 'JSON 参数' }}
      </button>
    </div>
  </form>
</template>

<style scoped>
.args, label { display: grid; gap: 6px; font-size: 12px; overflow-wrap: anywhere; }
.field { min-width: 0; width: 100%; }
.row { display: flex; gap: 6px; flex-wrap: wrap; }
p { color: var(--warn); }
</style>
