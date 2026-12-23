<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { extensionApi, type Release, type RunLog } from '@/api/extensions'
import ExtensionDraft from './ExtensionDraft.vue'

const props = defineProps<{ panel: 'extensions' | 'developer' | 'logs' }>()
const query = ref('')
const installedOnly = ref(false)
const busy = ref(false)
const issue = ref('')
const releases = ref<Release[]>([])
const logs = ref<RunLog[]>([])
const chosen = ref<Record<string, number>>({})
const permissionNames = new Map([
  ['note.read', '读取当前已保存的笔记标题与正文'],
  ['selection.read', '读取当前选区'],
  ['storage', '读写此插件的独立存储'],
  ['network', '经确认向指定服务发起请求'],
  ['ui', '在助手中展示表格'],
])
const statuses = new Map([['preview', '生成预览'], ['success', '成功'], ['error', '失败']])
const explain = (e: unknown) => e instanceof Error ? e.message : '操作失败'
const date = (value: string) => value?.replace('T', ' ').slice(0, 19)
const permission = (name: string) => permissionNames.get(name) ?? name

function compareVersions(a: Release, b: Release) {
  const left = a.manifest.version.split('.').map(Number)
  const right = b.manifest.version.split('.').map(Number)
  for (let i = 0; i < 3; i++) {
    const delta = (right[i] ?? 0) - (left[i] ?? 0)
    if (delta) return delta
  }
  return b.id - a.id
}

const groups = computed(() => {
  const all = new Map<string, Release[]>()
  const keyword = query.value.trim().toLowerCase()
  for (const r of releases.value) {
    if (props.panel === 'developer' && !r.mine) continue
    const key = r.authorId + ':' + r.manifest.id
    if (!all.has(key)) all.set(key, [])
    all.get(key)!.push(r)
  }
  return Array.from(all, ([key, items]) => {
    const versions = items.sort(compareVersions)
    const current = versions.find(v => v.installed)
    const release = versions.find(v => v.id === chosen.value[key]) ?? versions[0]!
    const matches = versions.some(({ manifest: m }) =>
      [m.id, m.name, m.description, m.runtime, ...m.tools.flatMap(t => [t.name, t.description])]
        .join(' ').toLowerCase().includes(keyword))
    return { key, release, versions, current, matches }
  }).filter(g => g.matches && (!installedOnly.value || g.current))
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

watch(() => props.panel, () => {
  query.value = ''
  installedOnly.value = false
  void refresh()
}, { immediate: true })

function saved() {
  chosen.value = {}
  query.value = ''
  installedOnly.value = false
  void refresh()
}

function installLabel(r: Release, current?: Release) {
  if (r.installed) return '卸载'
  if (!current) return '安装'
  return compareVersions(r, current) > 0 ? '回退到此版本' : '更新到此版本'
}

async function act(release: Release, operation: 'install' | 'publish' | 'download', current?: Release) {
  if (busy.value) return
  const m = release.manifest
  const title = m.name + ' · v' + m.version
  const publishing = !release.published
  const install = !release.installed
  if (operation !== 'download') {
    let action: string
    let message: string
    if (operation === 'publish') {
      action = publishing ? '公开发布' : '下架'
      message = publishing
        ? '其他用户将可以查看工具说明、服务地址并下载此版本的插件包。请确保没有私密信息。'
        : '将此版本从公开市场下架？'
    } else {
      action = installLabel(release, current)
      const grants = m.permissions.map(p => '• ' + permission(p)).join('\n')
      message = install
        ? [current ? '将替换已安装的 v' + current.manifest.version : '', '作者 #' + release.authorId,
          m.endpoint, '请求权限', grants || '无额外权限',
          '安装后工具会出现在所有笔记的助手中。请只授权给信任的插件。'].filter(Boolean).join('\n')
        : '确认卸载此版本并删除它的独立存储？写作助手也将停止调用其工具。'
    }
    const yes = await ElMessageBox.confirm(message, action + ' · ' + title, {
      confirmButtonText: operation === 'install' && install ? '同意权限并安装' : action,
      cancelButtonText: '取消', closeOnClickModal: false, customClass: 'ext-approval',
    }).then(() => true, () => false)
    if (!yes || busy.value) return
  }
  busy.value = true
  try {
    if (operation === 'download') return await extensionApi.download(release)
    if (operation === 'publish') {
      await extensionApi.publish(release.id, publishing)
      ElMessage.success(publishing ? '版本已公开' : '版本已下架')
    } else if (install) {
      await extensionApi.install(release.id, m.permissions)
      ElMessage.success('已安装，请在笔记的「AI 助手 → 插件」中运行')
    } else {
      await extensionApi.uninstall(release.id)
      ElMessage.success('已卸载')
    }
    await refresh()
  } catch (e) {
    ElMessage.error(explain(e))
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <ExtensionDraft v-if="panel === 'developer'" @saved="saved" />
  <div class="line">
    <h2>{{ panel === 'developer' ? '我的版本' : panel === 'logs' ? '最近调用' : '社区扩展' }}</h2>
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
  <div v-else-if="groups.length" class="cards">
    <article v-for="{ key, versions, current, release: r } in groups" :key="key" class="card extension">
      <header>
        <div class="line">
          <span class="chip chip--brand">{{ r.manifest.runtime === 'mcp' ? 'MCP' : 'JavaScript' }}</span>
          <span v-if="r.mine" class="chip">{{ r.published ? '已公开' : '未公开' }}</span>
          <small v-if="current" class="muted">已安装 v{{ current.manifest.version }}</small>
        </div>
        <h3>{{ r.manifest.name }}</h3>
        <p class="muted">{{ r.manifest.id }} · 作者 #{{ r.authorId }} · {{ date(r.createdAt) }}</p>
      </header>
      <p>{{ r.manifest.description }}</p>
      <p v-if="r.manifest.endpoint" class="endpoint">{{ r.manifest.endpoint }}</p>
      <details :key="r.id">
        <summary>查看 {{ r.manifest.tools.length }} 个工具与 {{ r.manifest.permissions.length }} 项权限</summary>
        <ul><li v-for="grant in r.manifest.permissions" :key="grant">{{ permission(grant) }}</li></ul>
        <section v-for="tool in r.manifest.tools" :key="tool.name">
          <strong>{{ tool.name }}</strong> · {{ tool.description }}
          <pre>{{ JSON.stringify(tool.inputSchema, null, 2) }}</pre>
        </section>
      </details>
      <footer>
        <div class="line">
          <label>版本
            <select :value="r.id" class="field" :disabled="busy"
              @change="chosen[key] = Number(($event.target as HTMLSelectElement).value)">
              <option v-for="v in versions" :key="v.id" :value="v.id">
                {{ v.manifest.version }}{{ v.installed ? ' · 当前' : '' }}
              </option>
            </select>
          </label>
          <button type="button" class="btn btn--sm" :disabled="busy" @click="act(r, 'download')">下载 ZIP</button>
        </div>
        <div class="line">
          <button type="button" class="btn btn--sm" :class="r.installed ? 'btn--danger' : 'btn--primary'" :disabled="busy"
            @click="act(r, 'install', current)">{{ installLabel(r, current) }}</button>
          <RouterLink v-if="r.installed" class="btn btn--sm" :to="{ path: '/notes', query: { extension: r.id } }">打开笔记测试</RouterLink>
          <button v-if="r.mine" class="btn btn--sm" :disabled="busy" @click="act(r, 'publish')">
            {{ r.published ? '下架' : '公开发布' }}
          </button>
        </div>
      </footer>
    </article>
  </div>
  <p v-else-if="!busy" class="muted card">
    {{ query || installedOnly ? '未找到匹配的扩展，试试其他条件。' :
      panel === 'developer' ? '还没有你的版本。上传 ZIP 或连接一个 MCP 服务即可开始。' : '暂时没有扩展。前往「开发者中心」添加新工具。' }}
  </p>
</template>

<style scoped>
:global(.ext-approval .el-message-box__message) { white-space: pre-wrap; overflow-wrap: anywhere; max-height: 52vh; overflow: auto; }
h2 { font-size: 17px; margin-right: 12px; }
h3 { font-size: 17px; margin-block: 10px 4px; }
.cards { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 330px), 1fr)); gap: var(--sp-4); align-items: start; }
.line { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; font-size: 13px; }
:global(.ext-approval .el-message-box__title) { overflow-wrap: anywhere; }
.search { flex: 1 1 200px; min-width: 0; }
.extension, p.card, .logs { font-size: 13px; padding: var(--sp-5); }
.extension { grid-template-columns: minmax(0, 1fr); display: grid; gap: 12px; overflow-wrap: anywhere; }
.endpoint, pre { background: var(--paper-muted); padding: 8px; font-size: 12px; white-space: pre-wrap; border-radius: var(--r-md); }
summary { cursor: pointer; color: var(--brand-text); }
ul { padding-left: 20px; }
footer { display: grid; gap: 12px; padding-top: 12px; border-top: 1px solid var(--paper-line); }
select.field { display: inline-block; width: auto; margin-left: 4px; }
.logs { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; text-align: left; }
td, th { border-bottom: 1px solid var(--paper-line); padding: 8px; }
td:first-child { overflow-wrap: anywhere; }
</style>
