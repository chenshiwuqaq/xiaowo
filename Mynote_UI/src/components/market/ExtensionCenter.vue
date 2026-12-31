<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {disclosure} from '@/api/platform'
import { extensionApi, type Release, type RunLog } from '@/api/extensions'
import AppPagination from '@/components/common/AppPagination.vue'
import ExtensionCard from './ExtensionCard.vue'
import ExtensionDetailDialog from './ExtensionDetailDialog.vue'
import { groupReleases } from './extensionGroups'

const props = defineProps<{ panel: 'extensions' | 'logs' }>()
const query = ref('')
const installedOnly = ref(false)
const busy = ref(false)
const issue = ref('')
const releases = ref<Release[]>([])
const logs = ref<RunLog[]>([])
const chosen = ref<Record<string, number>>({})
const detail = ref<{ release: Release; interactive: boolean } | null>(null)
const permissionNames = new Map([
  ['note.read', '读取当前已保存的笔记标题与正文'],
  ['selection.read', '读取当前选区'],
  ['storage', '读写此插件的独立存储'],
  ['network', '经确认向指定服务发起请求'],
  ['ui', '在助手中展示表格'],
])
const permissionName = (name: string) => permissionNames.get(name) ?? name
const statuses = new Map([['preview', '生成预览'], ['success', '成功'], ['error', '失败']])
const explain = (e: unknown) => (e instanceof Error ? e.message : '操作失败')
const date = (value: string) => value?.replace('T', ' ').slice(0, 19)

const groups = computed(() =>
  groupReleases(releases.value, chosen.value, { query: query.value, installedOnly: installedOnly.value }),
)

const PAGE_SIZE = 5
const page = ref(1)
const pageCount = computed(() => Math.max(1, Math.ceil(groups.value.length / PAGE_SIZE)))
const pagedGroups = computed(() => groups.value.slice((page.value - 1) * PAGE_SIZE, page.value * PAGE_SIZE))
watch([query, installedOnly, () => props.panel], () => {
  page.value = 1
})
watch(pageCount, (count) => {
  if (page.value > count) page.value = count
})

let generation = 0
async function refresh() {
  const ticket = ++generation
  busy.value = true
  issue.value = ''
  try {
    if (props.panel === 'logs') {
      const data = await extensionApi.logs()
      if (ticket === generation) logs.value = data
    } else {
      const data = await extensionApi.list()
      if (ticket === generation) releases.value = data
    }
  } catch (e) {
    if (ticket === generation) issue.value = explain(e)
  } finally {
    if (ticket === generation) busy.value = false
  }
}

watch(
  () => props.panel,
  () => {
    query.value = ''
    installedOnly.value = false
    void refresh()
  },
  { immediate: true },
)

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

type CardAction = 'install' | 'uninstall' | 'publish' | 'download' | 'remove' | 'detail'

async function handleAction(action: CardAction, release: Release, current?: Release) {
  if (busy.value) return
  const manifest = release.manifest
  const title = manifest.name + ' · v' + manifest.version
  if (action === 'publish' || action === 'remove') return
  if (action === 'detail') {
    const versions = releases.value.filter((item) => item.authorId === release.authorId && item.manifest.id === manifest.id)
    detail.value = { release, interactive: versions.some((item) => item.published) }
    return
  }
  if (action === 'download') {
    busy.value = true
    try {
      await extensionApi.download(release)
    } catch (e) {
      ElMessage.error(explain(e))
    } finally {
      busy.value = false
    }
    return
  }
  const uninstall = action === 'uninstall'
  const grants = manifest.platform?disclosure(manifest,current):manifest.permissions.map((p) => '• ' + permissionName(p)).join('\n')
  const message = uninstall
    ? '确认卸载此版本并删除它的独立存储？写作助手也将停止调用其工具。'
    : [
        current ? '将替换已安装的 v' + current.manifest.version : '',
        '作者 #' + release.authorId,
        manifest.endpoint,
        '请求权限',
        grants || '无额外权限',
        manifest.platform?'在已安装中打开。':'安装后工具会出现在笔记助手中。',
      ]
        .filter(Boolean)
        .join('\n')
  const ok = await confirm((uninstall ? '卸载' : '安装') + ' · ' + title, message, uninstall ? '卸载' : '同意权限并安装')
  if (!ok) return
  busy.value = true
  try {
    if (uninstall) {
      await extensionApi.uninstall(release.id)
      ElMessage.success('已卸载')
    } else {
      await extensionApi.install(release.id, manifest.permissions,manifest.platform?.digest)
      ElMessage.success(manifest.platform?'请从已安装打开插件':'已安装，请在笔记的「AI 助手 → 插件」中运行')
    }
    await refresh()
  } catch (e) {
    ElMessage.error(explain(e))
  } finally {
    busy.value = false
  }
}

function selectVersion(key: string, id: number) {
  chosen.value[key] = id
}
</script>

<template>
  <div class="extension-center">
    <div class="line">
      <h2>{{ panel === 'logs' ? '最近调用' : '社区扩展' }}</h2>
      <template v-if="panel !== 'logs'">
        <input v-model="query" class="field search" type="search" aria-label="搜索扩展" placeholder="搜索扩展、工具或平台" />
        <label><input v-model="installedOnly" type="checkbox" /> 已安装</label>
      </template>
      <button class="btn btn--sm" :disabled="busy" @click="refresh">{{ busy ? '处理中…' : '刷新' }}</button>
    </div>
    <p v-if="issue" class="card muted" role="alert">{{ issue }}</p>
    <template v-else-if="panel === 'logs'">
      <div v-if="logs.length" class="card logs">
        <table>
          <thead><tr><th>工具</th><th>状态</th><th>调用时间</th></tr></thead>
          <tbody>
            <tr v-for="(log, i) in logs" :key="i">
              <td>{{ log.tool }}</td>
              <td>{{ statuses.get(log.status) ?? log.status }}</td>
              <td>{{ date(log.createdAt) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else-if="!busy" class="muted">暂无扩展调用记录。</p>
    </template>
    <template v-else-if="groups.length">
      <div class="cards">
        <ExtensionCard
          v-for="group in pagedGroups"
          :key="group.key"
          :group="group"
          mode="community"
          :busy="busy"
          @select="id => selectVersion(group.key, id)"
          @action="handleAction"
        />
      </div>
      <AppPagination :page="page" :page-count="pageCount" :total="groups.length" @update:page="page = $event" />
    </template>
    <p v-else-if="!busy" class="muted card">
      {{ query || installedOnly ? '未找到匹配的扩展，试试其他条件。' : '暂时没有扩展。前往「开发者中心」添加新工具。' }}
    </p>

    <ExtensionDetailDialog
      :release="detail?.release ?? null"
      :interactive="detail?.interactive ?? false"
      @close="detail = null"
      @changed="refresh"
    />
  </div>
</template>

<style scoped>
.extension-center {
  display: grid;
  gap: var(--sp-4);
  font-size: 13px;
}
.line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
h2 {
  font-size: 17px;
  margin-right: 12px;
}
.cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 330px), 1fr));
  gap: var(--sp-4);
  align-items: start;
}
.search {
  flex: 1 1 200px;
  min-width: 0;
}
.logs {
  overflow-x: auto;
  padding: var(--sp-5);
}
table {
  width: 100%;
  border-collapse: collapse;
  text-align: left;
}
td,
th {
  border-bottom: 1px solid var(--paper-line);
  padding: 8px;
}
td:first-child {
  overflow-wrap: anywhere;
}
p.card {
  margin: 0;
  padding: var(--sp-5);
  font-size: 13px;
}
:global(.ext-approval .el-message-box__message) {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 52vh;
  overflow: auto;
}
</style>
