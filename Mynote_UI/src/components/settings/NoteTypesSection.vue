<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { aiToolApi, userApi } from '@/api'
import type { AiTool, NoteType, NoteTypeEdit, WritingMode } from '@/api/types'
import { useUserStore } from '@/stores/user'
import { notifyPreferences } from '@/utils/aiPreferences'

const user = useUserStore()
const route = useRoute()
const catalog = computed(() => user.profile?.noteTypes)
const tools = ref<AiTool[]>([])
const loading = ref(true)
const loadError = ref('')
const saving = ref(false)
const error = ref('')
const editing = ref<NoteType>()
const draft = ref<NoteTypeEdit>()
const query = ref('')
const styles: Record<WritingMode, string> = {
  general: '通用', research: '科研', creation: '小说', life: '生活',
}

function selected(type: NoteType) {
  return tools.value.filter(t => type.plugins.includes(t.id) || (type.allExtensions && t.id.startsWith('ext:')))
}

const filtered = computed(() => tools.value.filter(tool =>
  [tool.name, tool.description, tool.id].join(' ').toLowerCase().includes(query.value.trim().toLowerCase()),
))
const unavailable = computed(() => draft.value?.plugins.filter(id => !tools.value.some(t => t.id === id)) ?? [])

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const [profile, list] = await Promise.all([user.fetchProfile(true), aiToolApi.list()])
    if (!profile) return
    tools.value = list
    const fromEditor = profile.noteTypes.items.find(item => item.id === Number(route.query.type))
    if (fromEditor) edit(fromEditor)
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : '类型与插件加载失败'
  } finally {
    loading.value = false
  }
}
onMounted(load)

function edit(type?: NoteType) {
  editing.value = type
  query.value = ''
  error.value = ''
  const ids = type ? [...new Set([...type.plugins, ...selected(type).map(t => t.id)])] : []
  draft.value = {
    name: type?.name ?? '', mode: type?.mode ?? 'general', plugins: ids,
    makeDefault: !!type && type.id === catalog.value?.defaultId,
  }
}

async function save() {
  if (!draft.value || !user.profile || saving.value) return
  const owner = user.profile.id
  const data = { ...draft.value, name: draft.value.name.trim() }
  if (!data.name) {
    error.value = '请填写类型名称'
    return
  }
  saving.value = true
  error.value = ''
  try {
    const result = await userApi.saveNoteType(editing.value?.id, data)
    if (user.profile?.id !== owner) return
    user.profile.noteTypes = result
    draft.value = undefined
    notifyPreferences()
    ElMessage.success(`已${editing.value ? '保存' : '创建'}「${data.name}」`)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '保存失败，请重试'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <section class="card types">
    <div class="line">
      <h2>笔记类型</h2>
      <button v-if="!draft" data-guide="types" type="button" class="btn btn--primary btn--sm" :disabled="loading || !!loadError"
        @click="edit()">＋ 新建类型</button>
    </div>
    <div v-if="loadError" class="line" role="alert">
      {{ loadError }} <button class="btn btn--sm" @click="load">重新加载</button>
    </div>
    <p v-else-if="loading">正在加载类型与插件…</p>

    <form v-else-if="draft" @submit.prevent="save">
      <h3>{{ editing ? '编辑「' + editing.name + '」' : '新建类型' }}</h3>
      <fieldset :disabled="saving">
        <div class="fields">
          <label>类型名称
            <input class="field" v-model="draft.name" maxlength="16" placeholder="例如，旅行手册" required />
          </label>
          <label>AI 写作风格
            <select v-model="draft.mode" class="field">
              <option v-for="(label, value) in styles" :key="value" :value="value">{{ label }}</option>
            </select>
          </label>
        </div>
        <p class="hint">写作风格用于 AI 补全和推荐提问。修改名称后，已有笔记会同步显示新名称。</p>
        <label class="choice">
          <input type="checkbox" v-model="draft.makeDefault" :disabled="editing?.id === catalog?.defaultId" />
          新建笔记时默认使用此类型
        </label>
        <hr class="divider" />
        <div class="line">
          <h3>助手插件 · 已选 {{ draft.plugins.length }}</h3>
          <button type="button" class="btn btn--sm" @click="draft.plugins = []">清空选择</button>
        </div>
        <p class="hint">勾选后会在该类型的 AI 助手中显示。可委托的插件也会进入助手的候选工具列表。</p>
        <input v-if="tools.length > 6" type="search" class="field" v-model="query" placeholder="搜索插件名称或说明" />
        <div class="plugins">
          <label v-for="(tool, i) in filtered" :key="tool.id" :data-guide="i === 0 ? 'plugins' : undefined"
            class="choice plugin" :class="{ picked: draft.plugins.includes(tool.id) }">
            <input type="checkbox" v-model="draft.plugins" :value="tool.id" />
            <span>
              <strong>{{ tool.name }}</strong>
              <small>{{ tool.id.startsWith('ext:') ? '扩展' : tool.origin === 'builtin' ? '内置' : '我的插件' }}{{ tool.requiresModel ? ' · 需要模型' : '' }}{{ tool.outbound ? ' · 需确认' : '' }}</small>
              <span v-if="tool.description" class="hint">{{ tool.description }}</span>
            </span>
          </label>
          <p v-if="!filtered.length" class="hint">{{ query ? '没有匹配的插件' : '暂无可用插件' }}</p>
          <label v-for="id in unavailable" :key="id" class="choice">
            <input type="checkbox" v-model="draft.plugins" :value="id" />{{ id }}（暂不可用）
          </label>
        </div>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <div class="actions">
          <button type="button" class="btn" @click="draft = undefined">取消</button>
          <button class="btn btn--primary">{{ saving ? '保存中…' : editing ? '保存修改' : '创建类型' }}</button>
        </div>
      </fieldset>
    </form>

    <template v-else-if="catalog">
      <p class="hint">默认类型用于新建笔记。书写时可随时切换类型，助手插件也会随之切换。</p>
      <div class="list">
        <article v-for="item in catalog.items" :key="item.id">
          <div class="line">
            <h3>{{ item.name }} <span v-if="catalog.defaultId === item.id" class="chip chip--brand">默认</span></h3>
            <button type="button" class="btn btn--sm" :aria-label="'编辑' + item.name" @click="edit(item)">编辑</button>
          </div>
          <p class="hint">{{ styles[item.mode] }}风格 · {{ selected(item).length }} 个可用插件</p>
          <div class="tags">
            <span v-for="tool in selected(item).slice(0, 3)" :key="tool.id" class="chip">{{ tool.name }}</span>
            <span v-if="selected(item).length > 3" class="chip">+{{ selected(item).length - 3 }}</span>
          </div>
        </article>
      </div>
      <div class="line">
        <RouterLink to="/market?panel=developer">管理我的插件 ›</RouterLink>
        <RouterLink to="/notes">去书写 ›</RouterLink>
      </div>
    </template>
  </section>
</template>

<style scoped>
.types, form { display: grid; gap: 14px; grid-template-columns: minmax(0,1fr); font-size: 13px; }
h2 { font-size: 17px; }
h3 { font-size: 15px; overflow-wrap: anywhere; }
.line, .tags, .choice, .actions { display: flex; align-items: center; gap: 8px; }
.line { justify-content: space-between; }
.list, .fields, .plugins { display: grid; gap: 12px; grid-template-columns: repeat(2,minmax(0,1fr)); }
article, .plugin { padding: 14px; border: 1px solid var(--paper-line); border-radius: var(--r-md); background: var(--paper-raised); }
.hint { color: var(--ink-2); font-size: 12px; display: block; }
article .hint, label .field, .tags, .actions { margin-top: 7px; }
.tags { flex-wrap: wrap; }
.tags .chip { display: block; max-width: 100%; text-overflow: ellipsis; overflow: hidden; }
fieldset { padding: 0; margin: 0; min-width: 0; border: 0; display: grid; gap: 12px; }
.field { width: 100%; }
.divider { margin: 2px 0; }
.choice { cursor: pointer; overflow-wrap: anywhere; }
input[type=checkbox] { accent-color: var(--brand-base); flex: none; margin: 0; }
.plugin { align-items: flex-start; }
.plugin input { margin-top: 5px; }
.plugin small { display: block; color: var(--brand-text); margin-bottom: 4px; }
.plugin.picked { background: var(--brand-soft); border-color: var(--brand-base); }
.plugins { max-height: 380px; overflow-y: auto; align-content: start; }
.actions { justify-content: flex-end; }
.error { color: var(--danger); }
@media (max-width: 620px) {
  .fields, .plugins, .list { grid-template-columns: minmax(0,1fr); }
  .types { padding: 14px; }
}
</style>
