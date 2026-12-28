<script setup lang="ts">
// Bundle the SVG sprite once. Vditor normally injects an inline script, blocked by the desktop CSP.
import 'vditor/dist/js/icons/ant.js'
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { editorControls } from '../src/components/notes/editorControls'
import { shallowRef } from 'vue'
import { markdownOffset, surface, editorRange } from '../src/components/notes/editorPosition'
import WritingCompanion from '../src/components/notes/WritingCompanion.vue'
import Vditor from 'vditor'
import 'vditor/dist/index.css'
import '../src/styles/editorFonts.css'
import type { DesktopRepository } from './repository'

const props = defineProps<{
  repo: DesktopRepository
  content: string
  dark: boolean
  locked: boolean
  online: boolean
  cloudId?: number
  draftCompletion: boolean
  title: string
  noteType: number
  blocked: boolean
  configured: boolean
}>()
const emit = defineEmits<{
  edited: []
  accepted: []
  action: [key: string, instruction?: string]
  error: [message: string]
  ready: []
}>()
const host = ref<HTMLDivElement>()
let editor: Vditor | undefined
let ready = false,
  composing = false,
  uploads = 0
let last = ''
function composition(value: boolean) {
  composing = value
  if (!value) queueMicrotask(changed)
}
function changed() {
  if (!ready || composing || props.locked) return
  if (editor?.getValue() !== last) emit('edited')
}
function read() {
  if (composing) throw Error('请完成输入法选词后再保存')
  if (uploads) throw Error('图片还在保存，请稍后重试')
  if (!ready) return props.content
  const text = editor!.getValue()
  if (text === last) return props.content
  return text.replaceAll('http://xwasset.localhost/upload/image/', '/upload/image/')
}
function acknowledge(text: string) {
  if (ready && !composing && !uploads && read() === text) last = editor!.getValue()
}
const instance = shallowRef<Vditor>()
function capture() {
  const el = editor && surface(editor)
  if (!editor || !el) return { selection: '' }
  const selection = editor.getSelection() || ''
  const raw = markdownOffset(editor, selection, editorRange(el))
  const offset =
    raw == null
      ? undefined
      : editor.getValue().slice(0, raw).replaceAll('http://xwasset.localhost/upload/image/', '/upload/image/')
          .length
  return { selection, offset }
}
defineExpose({ capture, read, acknowledge, composingNow: () => composing || uploads > 0 })
onMounted(() => {
  editor = new Vditor(host.value!, {
    cdn: '/vditor',
    icon: undefined,
    lang: 'zh_CN',
    mode: 'ir',
    height: '100%',
    value: props.content.replace(/(\]\()\/upload\/image\//g, '$1http://xwasset.localhost/upload/image/'),
    cache: { enable: false },
    theme: props.dark ? 'dark' : 'classic',
    placeholder: '从这里开始写…',
    ...editorControls(),
    preview: {
      markdown: { autoSpace: false, sanitize: true, footnotes: true, toc: true, mark: true },
      theme: { current: props.dark ? 'dark' : 'light' },
      hljs: { style: props.dark ? 'native' : 'github' },
    },
    after: () => {
      if (!editor) return
      last = editor.getValue()
      ready = true
      instance.value = editor
      if (props.locked) editor.disabled()
      emit('ready')
    },
    input: changed,
    blur: changed,
    upload: {
      accept: 'image/png,image/jpeg,image/gif,image/webp',
      multiple: true,
      handler: async (files: File[]) => {
        uploads++
        try {
          for (const file of files) {
            if (file.size > 16 * 1024 * 1024) throw Error('图片不能超过 16 MB')
            const data = await new Promise<string>((resolve, reject) => {
              const reader = new FileReader()
              reader.onload = () => resolve(String(reader.result).split(',')[1]!)
              reader.onerror = () => reject(Error('图片读取失败'))
              reader.readAsDataURL(file)
            })
            const url = await props.repo.call<string>('image', { data })
            editor?.insertValue('![图片](' + url + ')')
          }
        } catch (e) {
          emit('error', String(e))
        } finally {
          uploads--
          changed()
        }
        return null
      },
    },
  })
})
watch(
  () => props.dark,
  (d) => editor?.setTheme(d ? 'dark' : 'classic', d ? 'dark' : 'light', d ? 'native' : 'github'),
)
watch(
  () => props.locked,
  (lock) => {
    if (ready) {
      if (lock) editor?.disabled()
      else editor?.enable()
    }
  },
)
onBeforeUnmount(() => {
  ready = false
  editor?.destroy()
  editor = undefined
})
</script>
<template>
  <div
    class="editor"
    @compositionstart.capture="composition(true)"
    @compositionend.capture="composition(false)"
    @input.capture="!composing && emit('edited')"
  >
    <div ref="host"></div>
    <WritingCompanion
      v-if="instance && online"
      :editor="instance"
      :note-id="cloudId"
      :draft-completion="draftCompletion"
      :note-type="noteType"
      :title="title"
      :configured="configured"
      :blocked="blocked || locked"
      @changed="emit('accepted')"
      @action="(k, i) => emit('action', k, i)"
    />
  </div>
</template>
