<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { checkImpact } from '@/api/composition'
import { aiToolApi, marketApi } from '@/api'
import type { AiToolDetail, MarketPlugin, MarketPluginDetail } from '@/api/types'
import AppPagination from '@/components/common/AppPagination.vue'
import { kindOfAiPlugin, kindOfMarketLabel } from './pluginKinds'
import PublishDialog from './PublishDialog.vue'
import PluginDetailDialog from './PluginDetailDialog.vue'
import AiPluginEditorDialog from './AiPluginEditorDialog.vue'

const props = defineProps<{
  kind: 'prompt' | 'xw'
  query: string
  tools: AiToolDetail[]
  entries: MarketPlugin[]
  loading: boolean
}>()
const emit = defineEmits<{ changed: []; 'switch-kind': [kind: 'prompt' | 'xw'] }>()

const PAGE_SIZE = 5

interface ListChip {
  text: string
  brand?: boolean
}

interface ListItem {
  key: string
  type: 'tool' | 'market'
  name: string
  toolId: string
  description: string
  chips: ListChip[]
  statusText: string
  statusOn: boolean
  stats?: { likes: number; comments: number; uses: number }
  tool?: AiToolDetail
  entry?: MarketPlugin
  primary?: MarketPlugin
  extra: MarketPlugin[]
}

// ---------- 本地 AI 插件（mn_ai_tool） ----------
const busyId = ref<number | null>(null)
const editorOpen = ref(false)
const editorTool = ref<AiToolDetail | null>(null)
const editorImport = ref(false)

function openNew() {
  editorTool.value = null
  editorImport.value = false
  editorOpen.value = true
}

function openImport() {
  editorTool.value = null
  editorImport.value = true
  editorOpen.value = true
}

function openEditTool(tool: AiToolDetail) {
  editorTool.value = tool
  editorImport.value = false
  editorOpen.value = true
}

function onEditorSaved(savedKind: 'prompt' | 'xw') {
  editorOpen.value = false
  emit('changed')
  if (savedKind !== props.kind) emit('switch-kind', savedKind)
}

function matchesQuery(values: (string | null | undefined)[]) {
  const keyword = props.query.trim().toLowerCase()
  if (!keyword) return true
  return values.join(' ').toLowerCase().includes(keyword)
}

const kindTools = computed(() => props.tools.filter((tool) => kindOfAiPlugin(tool.systemPrompt) === props.kind))
const kindEntries = computed(() => props.entries.filter((entry) => kindOfMarketLabel(entry.capabilityLabel) === props.kind))
const kindToolIds = computed(() => new Set(kindTools.value.map((tool) => tool.toolId)))
const entriesOf = (toolId: string) => kindEntries.value.filter((entry) => entry.toolId === toolId)

const visibleTools = computed(() =>
  kindTools.value.filter(
    (tool) =>
      matchesQuery([tool.name, tool.toolId, tool.description, props.kind==='xw'?'XW/1 快捷工作流':'提示词', tool.systemPrompt]) ||
      entriesOf(tool.toolId).some((entry) => matchesQuery([entry.name, entry.description, ...(entry.tags ?? [])])),
  ),
)

const orphanEntries = computed(() =>
  kindEntries.value.filter(
    (entry) =>
      !kindToolIds.value.has(entry.toolId) &&
      matchesQuery([entry.name, entry.toolId, entry.description, entry.capabilityLabel, ...(entry.tags ?? [])]),
  ),
)

/** 本地插件与仅市场发布的条目放进同一个列表，不再分两个区域展示。 */
const items = computed<ListItem[]>(() => {
  const toolItems = visibleTools.value.map<ListItem>((tool) => {
    const entries = entriesOf(tool.toolId)
    const primary = entries.find((entry) => entry.status === 1) ?? entries[0]
    const statusOn = entries.some((entry) => entry.status === 1)
    return {
      key: `tool:${tool.id ?? tool.toolId}`,
      type: 'tool',
      name: tool.name,
      toolId: tool.toolId,
      description: tool.description ?? '',
      chips: tool.enabled === false ? [{ text: '已停用' }] : [],
      statusText: statusOn ? '已上架' : '未上架',
      statusOn,
      stats: entries.length
        ? {
            likes: entries.reduce((sum, entry) => sum + (entry.likeCount ?? 0), 0),
            comments: entries.reduce((sum, entry) => sum + (entry.commentCount ?? 0), 0),
            uses: entries.reduce((sum, entry) => sum + (entry.useCount ?? 0), 0),
          }
        : undefined,
      tool,
      primary,
      extra: entries.filter((entry) => entry.id !== primary?.id),
    }
  })
  const marketItems = orphanEntries.value.map<ListItem>((entry) => ({
    key: `market:${entry.id}`,
    type: 'market',
    name: entry.name,
    toolId: entry.toolId,
    description: entry.description ?? '',
    chips: [
      ...(entry.capabilityLabel ? [{ text: entry.capabilityLabel, brand: true }] : []),
      { text: '仅市场发布' },
    ],
    statusText: entry.status === 1 ? '已上架' : '未上架',
    statusOn: entry.status === 1,
    stats: {
      likes: entry.likeCount ?? 0,
      comments: entry.commentCount ?? 0,
      uses: entry.useCount ?? 0,
    },
    entry,
    extra: [],
  }))
  return [...toolItems, ...marketItems]
})

const page = ref(1)
const pageCount = computed(() => Math.max(1, Math.ceil(items.value.length / PAGE_SIZE)))
const pageItems = computed(() => items.value.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE))

watch(
  () => [props.kind, props.query],
  () => {
    page.value = 1
  },
)
watch(pageCount, (count) => {
  if (page.value > count) page.value = count
})

function setPage(value: number) {
  page.value = value
}

async function toggleTool(tool: AiToolDetail) {
  if (tool.id == null) return
  busyId.value = tool.id
  try {
    if(!await checkImpact(tool.pluginId))return
    await aiToolApi.toggle(tool.id)
    emit('changed')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '操作失败')
  } finally {
    busyId.value = null
  }
}

async function removeTool(tool: AiToolDetail) {
  if (tool.id == null) return
  try {
    await ElMessageBox.confirm(`确定删除「${tool.name}」？删除后助手面板里不再显示它；已发布到市场的条目仍会保留。`, '删除插件', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  busyId.value = tool.id
  try {
    if(!await checkImpact(tool.pluginId))return
    await aiToolApi.remove(tool.id)
    ElMessage.success(`已删除「${tool.name}」`)
    emit('changed')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除失败')
  } finally {
    busyId.value = null
  }
}

// ---------- 旧市场发布条目（提示词 / XW/1） ----------
const publishOpen = ref(false)
const publishEditing = ref<MarketPluginDetail | null>(null)
const publishToolId = ref<number | undefined>(undefined)
const detailId = ref<number | null>(null)

function publishTool(tool: AiToolDetail) {
  if (tool.id == null) return
  publishToolId.value = tool.id
  publishEditing.value = null
  publishOpen.value = true
}

async function editEntry(entry: MarketPlugin) {
  try {
    publishEditing.value = await marketApi.detail(entry.id)
    publishToolId.value = undefined
    publishOpen.value = true
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载发布详情失败')
  }
}

async function toggleStatus(entry: MarketPlugin) {
  busyId.value = entry.id
  try {
    await marketApi.setStatus(entry.id, entry.status !== 1)
    ElMessage.success(entry.status !== 1 ? '已上架' : '已下架')
    emit('changed')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '操作失败')
  } finally {
    busyId.value = null
  }
}

async function removeEntry(entry: MarketPlugin) {
  try {
    await ElMessageBox.confirm(`确定删除市场发布「${entry.name}」？它的爱心、评论与使用记录会一并清除。`, '删除发布', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  busyId.value = entry.id
  try {
    await marketApi.remove(entry.id)
    ElMessage.success('已删除发布')
    emit('changed')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除失败')
  } finally {
    busyId.value = null
  }
}

function onPublished() {
  publishOpen.value = false
  emit('changed')
}
</script>

<template>
  <div class="ai-manager">
    <div class="line">
      <h3>我的{{ kind === 'xw' ? '快捷工作流' : '提示词插件' }}</h3>
      <div class="head-actions">
        <button type="button" class="btn btn--sm" @click="openImport">导入 JSON</button>
        <button type="button" class="btn btn--sm btn--primary" @click="openNew">新增插件</button>
      </div>
    </div>

    <p v-if="loading" class="muted tiny">加载我的插件…</p>
    <template v-else>
      <p v-if="!items.length" class="empty card muted">
        {{ query ? '没有匹配的插件，换个关键词试试。' : `还没有${kind === 'xw' ? '快捷工作流' : '提示词'}插件。点「新增插件」写一个只属于你的工具，或「导入 JSON」带入。` }}
      </p>
      <template v-else>
        <div class="list">
          <article v-for="item in pageItems" :key="item.key" class="card tool">
            <header class="tool__head">
              <div class="tool__name">
                <strong>{{ item.name }}</strong>
                <span class="chip">{{ item.toolId }}</span>
                <span
                  v-for="chip in item.chips"
                  :key="chip.text"
                  class="chip"
                  :class="{ 'chip--brand': chip.brand }"
                >
                  {{ chip.text }}
                </span>
              </div>
              <span class="status" :class="item.statusOn ? 'status--on' : 'status--off'">{{ item.statusText }}</span>
            </header>
            <p v-if="item.description" class="muted desc">{{ item.description }}</p>
            <div v-if="item.stats" class="stats" aria-label="插件统计">
              <span>❤ {{ item.stats.likes }}</span>
              <span>💬 {{ item.stats.comments }}</span>
              <span>⬇ {{ item.stats.uses }} 人使用</span>
            </div>
            <div class="ops">
              <template v-if="item.type === 'tool' && item.tool">
                <button type="button" class="btn btn--sm" @click="openEditTool(item.tool)">编辑</button>
                <button type="button" class="btn btn--sm" :disabled="busyId === item.tool.id" @click="toggleTool(item.tool)">
                  {{ item.tool.enabled === false ? '启用' : '停用' }}
                </button>
                <template v-if="item.primary">
                  <button type="button" class="btn btn--sm" @click="detailId = item.primary.id">查看</button>
                  <button type="button" class="btn btn--sm" @click="editEntry(item.primary)">编辑发布</button>
                  <button type="button" class="btn btn--sm" @click="publishTool(item.tool)">同步新版</button>
                  <button type="button" class="btn btn--sm" :disabled="busyId === item.primary.id" @click="toggleStatus(item.primary)">
                    {{ item.primary.status === 1 ? '下架' : '上架' }}
                  </button>
                  <button type="button" class="btn btn--sm btn--danger" :disabled="busyId === item.primary.id" @click="removeEntry(item.primary)">
                    删除发布
                  </button>
                </template>
                <button v-else type="button" class="btn btn--sm btn--primary" @click="publishTool(item.tool)">发布到市场</button>
                <button type="button" class="btn btn--sm btn--danger" :disabled="busyId === item.tool.id" @click="removeTool(item.tool)">
                  删除插件
                </button>
              </template>
              <template v-else-if="item.entry">
                <button type="button" class="btn btn--sm" @click="detailId = item.entry.id">查看</button>
                <button type="button" class="btn btn--sm" @click="editEntry(item.entry)">编辑发布</button>
                <button type="button" class="btn btn--sm" :disabled="busyId === item.entry.id" @click="toggleStatus(item.entry)">
                  {{ item.entry.status === 1 ? '下架' : '上架' }}
                </button>
                <button type="button" class="btn btn--sm btn--danger" :disabled="busyId === item.entry.id" @click="removeEntry(item.entry)">
                  删除发布
                </button>
              </template>
            </div>
            <div v-if="item.extra.length" class="extra-pubs">
              <div v-for="entry in item.extra" :key="entry.id" class="extra-pub">
                <span class="muted tiny">
                  {{ entry.status === 1 ? '已上架' : '未上架' }} · ❤ {{ entry.likeCount }} · 💬 {{ entry.commentCount }} · ⬇ {{ entry.useCount }} 人使用
                </span>
                <div class="ops">
                  <button type="button" class="btn btn--sm" @click="detailId = entry.id">查看</button>
                  <button type="button" class="btn btn--sm" @click="editEntry(entry)">编辑发布</button>
                  <button type="button" class="btn btn--sm" :disabled="busyId === entry.id" @click="toggleStatus(entry)">
                    {{ entry.status === 1 ? '下架' : '上架' }}
                  </button>
                  <button type="button" class="btn btn--sm btn--danger" :disabled="busyId === entry.id" @click="removeEntry(entry)">
                    删除发布
                  </button>
                </div>
              </div>
            </div>
          </article>
        </div>
        <AppPagination :page="page" :page-count="pageCount" :total="items.length" @update:page="setPage" />
      </template>
    </template>

    <AiPluginEditorDialog
      :open="editorOpen"
      :editing="editorTool"
      :kind="kind"
      :start-with-import="editorImport"
      @close="editorOpen = false"
      @saved="onEditorSaved"
    />
    <PublishDialog
      :open="publishOpen"
      :editing="publishEditing"
      :initial-tool-id="publishToolId ?? null"
      @close="publishOpen = false"
      @saved="onPublished"
    />
    <PluginDetailDialog :plugin-id="detailId" @close="detailId = null" @changed="emit('changed')" />
  </div>
</template>

<style scoped>
.ai-manager {
  display: grid;
  gap: var(--sp-3);
  font-size: 13px;
}
.line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
}
.line h3 {
  font-size: 15px;
}
.head-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.empty {
  margin: 0;
  padding: var(--sp-4);
  font-size: 13px;
  line-height: 1.7;
}
.list {
  display: grid;
  gap: var(--sp-3);
}
.tool {
  display: grid;
  gap: 10px;
  padding: var(--sp-4);
  overflow-wrap: anywhere;
}
.tool__head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--sp-2);
}
.tool__name {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 14px;
  min-width: 0;
}
.status {
  flex: none;
  padding-top: 2px;
  font-size: 12px;
  line-height: 1.5;
  white-space: nowrap;
}
.status--on {
  color: var(--brand-text);
}
.status--off {
  color: var(--ink-3);
}
.stats {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  color: var(--ink-2);
  font-size: 12.5px;
}
.desc {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.7;
}
.ops {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.extra-pubs {
  display: grid;
  gap: 8px;
}
.extra-pub {
  display: grid;
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid var(--paper-line-soft);
}
.tiny {
  font-size: 12px;
  line-height: 1.6;
}
.chip--off {
  color: var(--ink-4);
}
.btn--danger {
  color: color-mix(in srgb, var(--danger) 80%, var(--ink));
}
.btn--danger:hover {
  border-color: color-mix(in srgb, var(--danger) 50%, transparent);
  background: color-mix(in srgb, var(--danger) 10%, var(--paper-surface));
  color: color-mix(in srgb, var(--danger) 78%, var(--ink));
}
</style>
