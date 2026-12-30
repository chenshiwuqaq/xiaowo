<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { NoteChoice, NoteScope } from '@/api/types'

const props = defineProps<{ scope: NoteScope; busy: boolean }>()
const selected = defineModel<NoteChoice[]>({ required: true })
const query = ref('')
const searchBox = ref<HTMLInputElement>()
const expanded = ref(false)
const matches = ref<NoteChoice[]>([])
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
    if (ticket === sequence) searchError.value = e instanceof Error ? e.message : String(e)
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

async function open() {
  expanded.value = !expanded.value
  if (!expanded.value) return
  clearTimeout(timer)
  void search()
  await nextTick()
  searchBox.value?.focus()
}
onBeforeUnmount(() => {
  sequence++
  clearTimeout(timer)
})
defineExpose({ collapse: () => { expanded.value = false } })
const chosen = (n: NoteChoice) => selected.value.some(s => s.uid === n.uid)
const label = (n: NoteChoice) => n.title || '无标题笔记'

function toggle(n?: NoteChoice) {
  if (props.busy) return
  if (!n) selected.value = []
  else if (chosen(n)) selected.value = selected.value.filter(s => s.uid !== n.uid)
  else if (selected.value.length >= 50) ElMessage.warning('一次最多选择 50 篇')
  else selected.value = [...selected.value, n]
}
</script>

<template>
  <section class="scope">
    <header>
      <button class="mini ai__choose" type="button" :aria-expanded="expanded" @click="open">
        {{ expanded ? '收起搜索' : '＋ 选择笔记' }}
      </button>
      <span class="muted">{{ selected.length ? '仅用勾选的 ' + selected.length + ' 篇 · 长文按篇摘录' : '工具、插件、问答共用' }}</span>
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
  </section>
</template>

<style scoped>
.scope { display: grid; gap: 6px; padding: 6px 12px; font-size: 12px; min-height: 0; flex: none; max-height: 42%; overflow: auto; border-bottom: 1px solid var(--paper-line); }
header, .chips { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
header { justify-content: space-between; }
.mini { color: var(--brand-text); border: 0; background: none; padding: 3px 0; font-size: 12px; cursor: pointer; }
.mini:hover { text-decoration: underline; }
.mini:disabled { opacity: .5; cursor: default; }
.picker { padding: 8px; background: var(--paper-muted); border-radius: var(--r-md); }
.matches { max-height: 14vh; margin-top: 6px; overflow-y: auto; }
.matches label { display: flex; gap: 8px; padding: 5px; cursor: pointer; align-items: center; }
.matches label:hover { background: var(--brand-soft); }
.matches input { accent-color: var(--brand-base); }
.matches span, .chip { display: block; max-width: 100%; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.chips { max-height: 8vh; overflow-y: auto; }
.chip { cursor: pointer; }
small { font-size: 12px; line-height: 1.55; }
</style>
