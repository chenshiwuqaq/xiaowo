<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import type { CatalogChange, DesktopRepository, Folder, Status } from './repository'

const props = defineProps<{ status: Status; repo: DesktopRepository; busy: boolean; initialType?: number }>()
const emit = defineEmits<{ apply: [change: CatalogChange]; filter: [name: string]; error: [e: unknown] }>()
const tab = ref('folder')
const id = ref(0),
  parent = ref(0),
  name = ref(''),
  color = ref('#bb7451'),
  mode = ref('general')
const plugins = ref<string[]>([]),
  makeDefault = ref(false)
const tools = ref<{ id: string; name: string }[]>()
const writable = computed(() => props.status.online && props.status.writable && !props.status.expired)
function tree(
  nodes: Folder[],
  path = '',
  ancestors: number[] = [],
): (Folder & { path: string; ancestors: number[] })[] {
  return nodes.flatMap((n) => [
    { ...n, path: path + n.name, ancestors },
    ...tree(n.children ?? [], path + n.name + ' / ', [...ancestors, n.id]),
  ])
}
const folders = computed(() => tree(props.status.catalog?.folders ?? []))
const tags = computed(() => props.status.catalog?.tags ?? [])
const types = computed(() => props.status.catalog?.types?.items ?? [])
const options = computed(() =>
  tab.value === 'tag' ? tags.value : tab.value === 'type' ? types.value : folders.value,
)
const parents = computed(() =>
  folders.value.filter((f) => f.id !== id.value && !f.ancestors.includes(id.value)),
)
function choose(value = 0) {
  id.value = value
  const item = options.value.find((n) => n.id === value)
  name.value = item?.name ?? ''
  color.value = tags.value.find((n) => n.id === value)?.color || '#bb7451'
  parent.value = folders.value.find((n) => n.id === value)?.parentId ?? 0
  const type = types.value.find((n) => n.id === value)
  mode.value = type?.mode ?? 'general'
  plugins.value = [
    ...new Set([
      ...(type?.plugins ?? []),
      ...(type?.allExtensions
        ? (tools.value ?? []).filter((t) => t.id.startsWith('ext:')).map((t) => t.id)
        : []),
    ]),
  ]
  makeDefault.value = value === props.status.catalog?.types?.defaultId
}
async function changeTab(key: string) {
  tab.value = key
  choose()
  if (key === 'type' && writable.value && !tools.value) {
    try {
      tools.value = await props.repo.call('tools')
      if (tab.value === 'type') choose(id.value)
    } catch (e) {
      emit('error', e)
    }
  }
}
onMounted(async () => {
  if (props.initialType === undefined) return
  await changeTab('type')
  if (tab.value === 'type') choose(props.initialType)
})
function apply(action: string) {
  const f = folders.value.find((n) => n.id === id.value)
  if (
    action === 'delete' &&
    !window.confirm(
      tab.value === 'folder'
        ? '删除此目录及下级目录？其中的云端笔记将移入未分类。'
        : '从所有云端笔记移除这个标签？',
    )
  )
    return
  const data = {
    name: name.value.trim(),
    ...(tab.value === 'folder'
      ? { parentId: parent.value, icon: f?.icon, sortOrder: f?.sortOrder }
      : tab.value === 'tag'
        ? { color: color.value }
        : { plugins: plugins.value, mode: mode.value, makeDefault: makeDefault.value }),
  }
  emit('apply', { action, entity: tab.value, id: id.value || undefined, data })
}
</script>
<template>
  <h2>目录、标签与类型</h2>
  <button
    v-for="(text, k) in { folder: '目录', tag: '标签', type: '类型' }"
    :key="k"
    :class="{ active: tab === k }"
    @click="changeTab(k)"
  >
    {{ text }}
  </button>
  <p v-if="!writable">当前可查看本机缓存。管理需联网、服务开放写入并允许本账号上传。</p>
  <p v-else>这里的更改直接作用于云端账号。</p>
  <button v-if="writable" :class="{ active: !id }" @click="choose()">＋ 新建</button>
  <button v-for="n in options" :key="n.id" :class="{ active: id === n.id }" @click="choose(n.id)">
    <span v-if="'color' in n" :style="{ color: n.color }">●</span>
    {{ 'path' in n ? n.path : n.name }}
    {{ tab === 'type' && n.id === status.catalog?.types?.defaultId ? ' · 默认' : '' }}
  </button>
  <button v-if="tab === 'tag' && id" @click="emit('filter', tags.find((t) => t.id === id)!.name)">
    筛选笔记
  </button>
  <fieldset v-if="writable" :disabled="busy">
    <label>名称<input v-model="name" :maxlength="tab === 'type' ? 16 : tab === 'tag' ? 50 : 100" /></label>
    <template v-if="tab === 'folder'">
      <label
        >上级目录<select v-model="parent">
          <option :value="0">根目录</option>
          <option v-for="n in parents" :key="n.id" :value="n.id">{{ n.path }}</option>
        </select></label
      >
      <button v-if="id" @click="apply('move')">确认移动</button>
    </template>
    <label v-if="tab === 'tag'">标签颜色<input type="color" v-model="color" /></label>
    <template v-if="tab === 'type'">
      <select aria-label="写作模式" v-model="mode">
        <option
          v-for="(text, k) in { general: '通用', research: '科研', creation: '小说', life: '生活' }"
          :key="k"
          :value="k"
        >
          {{ text }}
        </option>
      </select>
      <label
        ><input
          type="checkbox"
          v-model="makeDefault"
          :disabled="id === status.catalog?.types?.defaultId"
        />默认类型</label
      >
      <p>绑定插件</p>
      <label v-for="t in tools" :key="t.id"
        ><input type="checkbox" v-model="plugins" :value="t.id" />{{ t.name }}</label
      >
    </template>
    <hr />
    <button
      class="primary"
      :disabled="!name.trim() || (tab === 'type' && !tools)"
      @click="apply(id ? 'update' : 'create')"
    >
      {{ id ? '保存名称与设置' : '创建' }}
    </button>
    <button v-if="id && tab !== 'type'" @click="apply('delete')">删除</button>
  </fieldset>
</template>
<style scoped>
fieldset {
  margin-top: 16px;
  border: 1px solid var(--paper-line);
  border-radius: 10px;
}
label {
  margin: 6px;
}
input:not([type='checkbox']) {
  background: var(--paper-surface);
  padding: 6px;
  border-radius: 6px;
}
</style>
