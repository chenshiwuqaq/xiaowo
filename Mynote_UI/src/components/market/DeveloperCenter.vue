<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PlatformDraft from './PlatformDraft.vue'
import {disclosure} from '@/api/platform'
import { impact } from '@/api/composition'
import { aiToolApi, marketApi } from '@/api'
import type { AiToolDetail, MarketPlugin } from '@/api/types'
import { extensionApi, type Release } from '@/api/extensions'
import AppSelect from '@/components/common/AppSelect.vue'
import AppPagination from '@/components/common/AppPagination.vue'
import ExtensionCard from './ExtensionCard.vue'
import ExtensionDetailDialog from './ExtensionDetailDialog.vue'
import ExtensionDraft from './ExtensionDraft.vue'
import PluginExampleDialog from './PluginExampleDialog.vue'
import AiPluginManager from './AiPluginManager.vue'
import { PLUGIN_KINDS, pluginKindInfo, kindOfAiPlugin, kindOfMarketLabel, type PluginKind } from './pluginKinds'
import { groupReleases } from './extensionGroups'

type ExtensionAction = 'install' | 'uninstall' | 'publish' | 'download' | 'remove' | 'detail'

const kind = ref<PluginKind>('prompt')
const query = ref('')
const tools = ref<AiToolDetail[]>([])
const entries = ref<MarketPlugin[]>([])
const releases = ref<Release[]>([])
const loadingTools = ref(false)
const loadingMarket = ref(false)
const loadingReleases = ref(false)
const toolIssue = ref('')
const marketIssue = ref('')
const releaseIssue = ref('')
const exampleKind = ref<PluginKind | null>(null)
const chosen = ref<Record<string, number>>({})
const extBusy = ref(false)
const extDetail = ref<{ release: Release; interactive: boolean } | null>(null)

const info = computed(() => pluginKindInfo(kind.value))
const loading = computed(() => loadingTools.value || loadingMarket.value || loadingReleases.value)
const draftRuntime = computed<'js' | 'mcp'>(() => (kind.value === 'mcp' ? 'mcp' : 'js'))

function explain(error: unknown) {
  return error instanceof Error && error.message ? error.message : '加载失败'
}

async function loadTools() {
  loadingTools.value = true
  toolIssue.value = ''
  try {
    tools.value = (await aiToolApi.mine()).filter(t=>!t.marketId)
  } catch (error) {
    toolIssue.value = 'AI 插件加载失败：' + explain(error)
  } finally {
    loadingTools.value = false
  }
}

async function loadMarket() {
  loadingMarket.value = true
  marketIssue.value = ''
  try {
    entries.value = await marketApi.mine()
  } catch (error) {
    marketIssue.value = '市场发布加载失败：' + explain(error)
  } finally {
    loadingMarket.value = false
  }
}

async function loadReleases() {
  loadingReleases.value = true
  releaseIssue.value = ''
  try {
    releases.value = await extensionApi.list()
  } catch (error) {
    releaseIssue.value = '扩展版本加载失败：' + explain(error)
  } finally {
    loadingReleases.value = false
  }
}

async function refresh() {
  await Promise.all([loadTools(), loadMarket(), loadReleases()])
}

function countFor(kindId: PluginKind) {
  if (kindId === 'v2' || kindId === 'js' || kindId === 'mcp') {
    return groupReleases(releases.value, {}, { mineOnly: true, runtime: kindId }).length
  }
  const localTools = tools.value.filter((tool) => kindOfAiPlugin(tool.systemPrompt) === kindId)
  const toolIds = new Set(localTools.map((tool) => tool.toolId))
  const orphans = entries.value.filter(
    (entry) => kindOfMarketLabel(entry.capabilityLabel) === kindId && !toolIds.has(entry.toolId),
  )
  return localTools.length + orphans.length
}

const kindOptions = computed(() =>
  PLUGIN_KINDS.map((item) => ({
    value: item.id,
    label: item.label,
    hint: `${countFor(item.id)} 个`,
  })),
)

function selectKind(value: string | number) {
  kind.value = value as PluginKind
  query.value = ''
}

function switchKind(next: 'prompt' | 'xw') {
  kind.value = next
}

const extensionGroups = computed(() =>
  groupReleases(releases.value, chosen.value, {
    mineOnly: true,
    runtime: kind.value==='v2'?'v2':kind.value === 'mcp' ? 'mcp' : 'js',
    query: query.value,
  }),
)

const EXT_PAGE_SIZE = 5
const extPage = ref(1)
const extensionPageCount = computed(() => Math.max(1, Math.ceil(extensionGroups.value.length / EXT_PAGE_SIZE)))
const pagedExtensionGroups = computed(() =>
  extensionGroups.value.slice((extPage.value - 1) * EXT_PAGE_SIZE, extPage.value * EXT_PAGE_SIZE),
)

watch([kind, query], () => {
  extPage.value = 1
})
watch(extensionPageCount, (count) => {
  if (extPage.value > count) extPage.value = count
})

function selectVersion(key: string, id: number) {
  chosen.value[key] = id
}

async function confirm(title: string, message: string, confirmButtonText: string) {
  return ElMessageBox.confirm(message, title, {
    confirmButtonText,
    cancelButtonText: '取消',
    closeOnClickModal: false,
    customClass: 'ext-approval',
  }).then(
    () => true,
    () => false,
  )
}

async function handleExtensionAction(action: ExtensionAction, release: Release, current?: Release) {
  if (extBusy.value) return
  const manifest = release.manifest
  const title = manifest.name + ' · v' + manifest.version
  if (action === 'detail') {
    const versions = releases.value.filter(
      (item) => item.authorId === release.authorId && item.manifest.id === manifest.id,
    )
    extDetail.value = { release, interactive: versions.some((item) => item.published) }
    return
  }
  if (action === 'download') {
    extBusy.value = true
    try {
      await extensionApi.download(release)
    } catch (error) {
      ElMessage.error(explain(error))
    } finally {
      extBusy.value = false
    }
    return
  }
  if (action === 'install' || action === 'uninstall') {
    const uninstall = action === 'uninstall'
    const permissions = manifest.platform?disclosure(manifest,current):manifest.permissions.map((p) => '• ' + permissionName(p)).join('\n')
    const message = uninstall
      ? '确认卸载此版本并删除它的独立存储？写作助手也将停止调用其工具。'
      : [
          current ? '将替换已安装的 v' + current.manifest.version : '',
          '作者 #' + release.authorId,
          manifest.endpoint,
          '请求权限',
          permissions || '无额外权限',
          manifest.platform?'在已安装中打开。':'安装后工具会出现在笔记助手中。',
        ]
          .filter(Boolean)
          .join('\n')
    const ok = await confirm(
      (uninstall ? '卸载' : '安装') + ' · ' + title,
      message+await impact(release.pluginId),
      uninstall ? '卸载' : '同意权限并安装',
    )
    if (!ok) return
    extBusy.value = true
    try {
      if (uninstall) {
        await extensionApi.uninstall(release.id)
        ElMessage.success('已卸载')
      } else {
        await extensionApi.install(release.id, manifest.permissions,manifest.platform?.digest)
        ElMessage.success(manifest.platform?'请从已安装打开插件':'已安装，请在笔记的「AI 助手 → 插件」中运行')
      }
      await refresh()
    } catch (error) {
      ElMessage.error(explain(error))
    } finally {
      extBusy.value = false
    }
    return
  }
  if (action === 'publish') {
    const publishing = !release.published
    const ok = await confirm(
      (publishing ? '公开发布' : '下架') + ' · ' + title,
      publishing
        ? '将公开工具定义和插件包，请检查私密信息。个人 MCP 地址不会公开。\n他人可引用的字段 · '+(manifest.tools.flatMap(t=>t.outputs?.filter(f=>f.open).map(f=>f.label)??[]).join('、')||'无')
        : '将此版本从公开市场下架？',
      publishing ? '公开发布' : '下架',
    )
    if (!ok) return
    extBusy.value = true
    try {
      await extensionApi.publish(release.id, publishing)
      ElMessage.success(publishing ? '版本已公开' : '版本已下架')
      await refresh()
    } catch (error) {
      ElMessage.error(explain(error))
    } finally {
      extBusy.value = false
    }
    return
  }
  if (action === 'remove') {
    const ok = await confirm(
      '删除版本 · ' + title,
      '确定删除这个版本？只有未公开发布且没有任何用户安装的版本可以删除。',
      '删除',
    )
    if (!ok) return
    extBusy.value = true
    try {
      await extensionApi.removeRelease(release.id)
      ElMessage.success('版本已删除')
      await refresh()
    } catch (error) {
      ElMessage.error(explain(error))
    } finally {
      extBusy.value = false
    }
  }
}

const permissionNames = new Map([
  ['note.read', '读取当前已保存的笔记标题与正文'],
  ['selection.read', '读取当前选区'],
  ['storage', '读写此插件的独立存储'],
  ['network', '经确认向指定服务发起请求'],
  ['ui', '在助手中展示表格'],
])
const permissionName = (name: string) => permissionNames.get(name) ?? name

onMounted(() => {
  void refresh()
})
</script>

<template>
  <div class="developer">
    <div class="head-line">
      <h2>我的创作</h2>
      <div class="controls">
        <AppSelect
          class="kind-select"
          :model-value="kind"
          :options="kindOptions"
          aria-label="选择插件类型"
          @update:model-value="selectKind"
        />
        <input v-model="query" class="field search" type="search" aria-label="搜索我的创作" placeholder="搜索我的创作" />
        <button type="button" class="btn btn--sm" :disabled="loading" @click="refresh">
          {{ loading ? '处理中…' : '刷新' }}
        </button>
      </div>
    </div>

    <section class="card guide">
      <div class="guide__text">
        <h3>{{ info.label }}</h3>
        <p class="muted summary">{{ info.summary }}</p>
        <dl v-if="kind!=='xw'" class="glossary">
          <div v-for="item in info.glossary" :key="item.term" class="glossary__row">
            <dt><code>{{ item.term }}</code></dt>
            <dd>{{ item.text }}</dd>
          </div>
        </dl>
      </div>
      <div class="guide__side">
        <button type="button" class="btn btn--sm" @click="exampleKind = kind">查看示例</button>
      </div>
    </section>

    <p v-if="toolIssue || marketIssue || releaseIssue" class="card muted" role="alert">
      {{ [toolIssue, marketIssue, releaseIssue].filter(Boolean).join('；') }}
    </p>

    <template v-if="kind === 'prompt' || kind === 'xw'">
      <AiPluginManager
        :kind="kind"
        :query="query"
        :tools="tools"
        :entries="entries"
        :loading="loadingTools || loadingMarket"
        @changed="refresh"
        @switch-kind="switchKind"
      />
    </template>

    <template v-else>
      <PlatformDraft v-if="kind==='v2'" @saved="refresh"/>
      <ExtensionDraft v-else :runtime="draftRuntime" @saved="refresh" />
      <div class="list-head">
        <h3>我的{{info.label}}</h3>
        <span class="muted tiny">{{ extensionGroups.length }} 个</span>
      </div>
      <template v-if="extensionGroups.length">
        <div class="cards">
          <ExtensionCard
            v-for="group in pagedExtensionGroups"
            :key="group.key"
            :group="group"
            mode="mine"
            :busy="extBusy"
            @select="id => selectVersion(group.key, id)"
            @action="handleExtensionAction"
          />
        </div>
        <AppPagination
          :page="extPage"
          :page-count="extensionPageCount"
          :total="extensionGroups.length"
          @update:page="extPage = $event"
        />
      </template>
      <p v-else-if="!loadingReleases" class="muted card empty">
        {{ query ? '没有匹配的插件，换个关键词试试。' : '还没有你的版本。上传 ZIP 或连接 MCP 服务即可开始。' }}
      </p>
    </template>

    <PluginExampleDialog :kind="exampleKind" @close="exampleKind = null" />
    <ExtensionDetailDialog
      :release="extDetail?.release ?? null"
      :interactive="extDetail?.interactive ?? false"
      @close="extDetail = null"
      @changed="refresh"
    />
  </div>
</template>

<style scoped>
.developer {
  display: grid;
  gap: var(--sp-4);
  font-size: 13px;
}

.head-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
}

.head-line h2 {
  font-size: 17px;
}

.controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
  flex: 1;
  justify-content: flex-end;
}

.kind-select {
  width: 170px;
}

.search {
  flex: 1 1 180px;
  min-width: 140px;
  max-width: 260px;
}

.guide {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--sp-3);
  padding: var(--sp-4) var(--sp-5);
}

.guide__text {
  flex: 1 1 320px;
  min-width: 0;
}

.guide__text h3 {
  font-size: 15px;
}

.summary {
  margin-top: 4px;
  line-height: 1.7;
}

.glossary {
  margin: var(--sp-3) 0 0;
  display: grid;
  gap: 5px;
}

.glossary__row {
  display: grid;
  grid-template-columns: minmax(100px, auto) minmax(0, 1fr);
  gap: var(--sp-2);
  align-items: baseline;
}

.glossary__row dt {
  justify-self: start;
}

.glossary__row code {
  padding: 1px 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--brand-base) 10%, transparent);
  color: var(--brand-text);
  font-family: var(--font-mono);
  font-size: 12px;
}

.glossary__row dd {
  margin: 0;
  color: var(--ink-2);
  font-size: 12.5px;
  line-height: 1.7;
}

.guide__side {
  flex: none;
}

.list-head {
  display: flex;
  align-items: baseline;
  gap: var(--sp-2);
}

.list-head h3 {
  font-size: 15px;
}

.cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 330px), 1fr));
  gap: var(--sp-4);
  align-items: start;
}

.empty {
  margin: 0;
  padding: var(--sp-4);
}

.tiny {
  font-size: 12px;
}

:global(.ext-approval .el-message-box__message) {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 52vh;
  overflow: auto;
}
</style>
