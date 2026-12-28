<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { aiApi, diagramApi } from '../src/api'
import type { Diagram } from '../src/api/types'
import type { Brief, DesktopRepository } from './repository'
import { diagramIds } from './review'
const props = defineProps<{
  repo: DesktopRepository
  rows: Pick<Brief, 'title' | 'id' | 'rev' | 'uid'>[]
  online: boolean
  dark: boolean
}>()
const gallery = ref<Diagram[]>([]),
  active = ref<Diagram>(),
  type = ref('mindmap'),
  image = ref(''),
  busy = ref(false),
  issue = ref('')
let alive = true
onBeforeUnmount(() => (alive = false))
async function act(task: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  issue.value = ''
  try {
    await task()
  } catch (e) {
    issue.value = String(e)
  } finally {
    busy.value = false
  }
}
async function cache(rows: Diagram[]) {
  gallery.value = rows
  await props.repo.call('deskCache', { name: 'diagrams', data: rows })
}
async function refresh() {
  const data = await diagramApi.list()
  await cache(
    data.map((d) => ({ ...d, code: d.code || gallery.value.find((c) => c.id === d.id)?.code || '' })),
  )
}
async function show(d: Diagram) {
  image.value = ''
  active.value = undefined
  if (!d.code && d.id) {
    if (!props.online) throw Error('此图尚未缓存，请联网打开一次')
    d = await diagramApi.detail(d.id)
    await cache(gallery.value.map((c) => (c.id === d.id ? d : c)))
  }
  active.value = d
  if (!d.code || d.code.length > 50000 || /%%\{|^\s*---/m.test(d.code))
    throw Error('图形语法或长度不适合预览，请查看源文')
  const { default: mermaid } = await import('mermaid')
  mermaid.initialize({
    securityLevel: 'strict',
    startOnLoad: false,
    theme: props.dark ? 'dark' : 'default',
    htmlLabels: false,
    suppressErrorRendering: true,
  })
  const { svg } = await mermaid.render('deskGraph' + Date.now(), d.code)
  if (alive) image.value = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg)
}
async function generate() {
  if (props.rows.length < 2) throw Error('请先在批量整理中勾选至少两篇笔记')
  const selected = []
  for (const row of props.rows) {
    const n = await props.repo.get(row.id)
    if (row.uid !== n.uid || row.rev !== n.rev) throw Error('笔记已变化，请重新勾选 ' + row.title)
    selected.push({ title: row.title, serverId: n.serverId, deleted: n.fields.deleted })
  }
  const noteIds = diagramIds(selected)
  if (!alive) return
  const d = await aiApi.generateDiagram({ noteIds, type: type.value, useAi: false })
  await show({ ...d, id: undefined, diagramType: type.value, noteIds: noteIds.join(',') })
}
async function save() {
  const d = active.value!
  const saved = await aiApi.saveDiagram({
    title: d.title.trim() || '逻辑图',
    code: d.code,
    noteIds: d.noteIds!,
    diagramType: d.diagramType,
  })
  active.value = { ...d, ...saved, code: d.code }
  if (active.value.id) await cache([active.value, ...gallery.value.filter((c) => c.id !== active.value!.id)])
  else await refresh()
}
async function remove(d: Diagram) {
  if (!d.id || !confirm('从云端图库和本机缓存删除「' + d.title + '」？')) return
  await diagramApi.remove(d.id)
  if (active.value?.id === d.id) {
    active.value = undefined
    image.value = ''
  }
  await cache(gallery.value.filter((c) => c.id !== d.id))
}
onMounted(() =>
  act(async () => {
    gallery.value = (await props.repo.call<Diagram[]>('deskCache', { name: 'diagrams' })) || []
  }),
)
</script>
<template>
  <h2>逻辑图</h2>
  <p>在批量整理中选择至少两篇笔记。根据云端已保存的正文生成，不使用 AI。</p>
  <select v-model="type" aria-label="图类型">
    <option
      v-for="(name, key) in { mindmap: '思维导图', flowchart: '流程图', graph: '关系图', timeline: '时间线' }"
      :value="key"
    >
      {{ name }}
    </option>
  </select>
  <button :disabled="busy || !online || rows.length < 2" @click="act(generate)">
    生成预览 · {{ rows.length }} 篇
  </button>
  <button :disabled="busy || !online" @click="act(refresh)">刷新云端图库</button>
  <p v-if="issue" role="alert">{{ issue }}</p>
  <p v-if="busy">正在处理…</p>
  <div v-if="active">
    <input aria-label="逻辑图名称" v-model="active.title" :readonly="!!active.id" />
    <button v-if="!active.id" :disabled="busy || !online || !image" class="primary" @click="act(save)">
      保存到图库
    </button>
    <img v-if="image" :src="image" :alt="active.title" />
    <details>
      <summary>查看源文</summary>
      <pre>{{ active.code }}</pre>
    </details>
  </div>
  <h3>本机图库 · 已缓存的图可离线查看</h3>
  <p v-if="!gallery.length">暂无缓存，联网后可刷新图库。</p>
  <div v-for="d in gallery" :key="d.id">
    <button :disabled="busy" @click="act(() => show(d))">
      {{ d.title }} · {{ d.code ? '已缓存' : '需联网' }}
    </button>
    <button :disabled="busy || !online" @click="act(() => remove(d))">删除</button>
  </div>
</template>
<style scoped>
img {
  display: block;
  max-height: 50vh;
  max-width: 100%;
  width: 100%;
  margin: 15px auto;
  object-fit: contain;
}
</style>
