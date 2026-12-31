<script setup lang="ts">
import AppSelect from '@/components/common/AppSelect.vue'
import type { Release } from '@/api/extensions'
import { type ExtensionGroup, compareVersions } from './extensionGroups'
import { computed } from 'vue'

type CardAction = 'install' | 'uninstall' | 'publish' | 'download' | 'remove' | 'detail'

const props = withDefaults(
  defineProps<{
    group: ExtensionGroup
    mode: 'community' | 'mine'
    busy?: boolean
  }>(),
  { busy: false },
)
const emit = defineEmits<{
  (e: 'select', id: number): void
  (e: 'action', action: CardAction, release: Release, current?: Release): void
}>()

const release = computed(() => props.group.release)
const current = computed(() => props.group.current)
const permissionNames = new Map([
  ['note.read', '读取当前已保存的笔记标题与正文'],
  ['selection.read', '读取当前选区'],
  ['storage', '读写此插件的独立存储'],
  ['network', '经确认向指定服务发起请求'],
  ['ui', '在助手中展示表格'],
])
const permission = (name: string) => permissionNames.get(name) ?? name

const versionOptions = computed(() =>
  props.group.versions.map((v) => ({
    value: v.id,
    label: 'v' + v.manifest.version + (v.installed ? ' · 当前' : ''),
  })),
)

const installLabel = computed(() => {
  const r = release.value
  if (r.installed) return '卸载'
  if (!current.value) return '安装'
  return compareVersions(r, current.value) > 0 ? '回退到此版本' : '更新到此版本'
})

function date(value: string) {
  return value?.replace('T', ' ').slice(0, 19)
}
</script>

<template>
  <article class="card extension">
    <header>
      <div class="line">
        <span class="chip chip--brand">{{ release.manifest.platform ? '站内插件 V2' : release.manifest.runtime === 'mcp' ? 'MCP' : 'JavaScript' }}</span>
        <span v-if="mode === 'mine'" class="chip">{{ release.published ? '已公开' : '未公开' }}</span>
        <small v-if="current" class="muted">已安装 v{{ current.manifest.version }}</small>
      </div>
      <h3>{{ release.manifest.name }}</h3>
      <p class="muted meta">{{ release.manifest.id }} · 作者 #{{ release.authorId }} · {{ date(release.createdAt) }}</p>
    </header>
    <p class="description">{{ release.manifest.description }}</p>
    <p v-if="release.manifest.endpoint" class="endpoint">{{ release.manifest.endpoint }}</p>
    <div class="stats" aria-label="插件统计">
      <span>❤ {{ release.likeCount }}</span>
      <span>💬 {{ release.commentCount }}</span>
      <span>⬇ {{ release.useCount }} 人使用</span>
    </div>
    <details :key="release.id">
      <summary>查看 {{ release.manifest.tools.length }} 个工具与 {{ release.manifest.permissions.length }} 项权限</summary>
      <ul>
        <li v-for="grant in release.manifest.permissions" :key="grant">{{ permission(grant) }}</li>
      </ul>
      <section v-for="tool in release.manifest.tools" :key="tool.name">
        <strong>{{ tool.name }}</strong> · {{ tool.description }}
        <pre>{{ JSON.stringify(tool.inputSchema, null, 2) }}</pre>
      </section>
    </details>
    <footer>
      <div class="line">
        <label class="version-picker">
          <span>版本</span>
          <AppSelect
            class="version-select"
            :model-value="release.id"
            :options="versionOptions"
            :disabled="busy"
            aria-label="选择版本"
            @update:model-value="emit('select', Number($event))"
          />
        </label>
        <button type="button" class="btn btn--sm" :disabled="busy" @click="emit('action', 'download', release)">下载 ZIP</button>
      </div>
      <div class="line">
        <button
          type="button"
          class="btn btn--sm"
          :class="release.installed ? 'btn--danger' : 'btn--primary'"
          :disabled="busy"
          @click="emit('action', release.installed ? 'uninstall' : 'install', release, current)"
        >
          {{ installLabel }}
        </button>
        <RouterLink v-if="release.installed&&release.manifest.platform" class="btn btn--sm" :to="{path:'/market',query:{panel:'installed',plugin:release.id}}">已安装</RouterLink>
        <RouterLink v-else-if="release.installed" class="btn btn--sm" :to="{ path: '/notes', query: { extension: release.id } }">
          在笔记中试用
        </RouterLink>
        <button v-if="mode === 'mine'" type="button" class="btn btn--sm" :disabled="busy" @click="emit('action', 'publish', release)">
          {{ release.published ? '下架' : '公开发布' }}
        </button>
        <button
          v-if="mode === 'mine'"
          type="button"
          class="btn btn--sm btn--danger"
          :disabled="busy || release.published"
          :title="release.published ? '请先下架，再删除版本' : '删除此私有版本'"
          @click="emit('action', 'remove', release)"
        >
          删除版本
        </button>
        <button type="button" class="btn btn--sm" :disabled="busy" @click="emit('action', 'detail', release)">评论 / 详情</button>
      </div>
    </footer>
  </article>
</template>

<style scoped>
.extension {
  display: grid;
  gap: 12px;
  padding: var(--sp-5);
  font-size: 13px;
  overflow-wrap: anywhere;
  align-content: start;
}
.line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
h3 {
  font-size: 17px;
  margin-block: 10px 4px;
}
.meta {
  font-size: 12px;
}
.description {
  margin: 0;
}
.endpoint,
pre {
  margin: 0;
  background: var(--paper-muted);
  padding: 8px;
  font-size: 12px;
  white-space: pre-wrap;
  border-radius: var(--r-md);
}
.stats {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  color: var(--ink-2);
  font-size: 12.5px;
}
summary {
  cursor: pointer;
  color: var(--brand-text);
}
ul {
  padding-left: 20px;
}
footer {
  display: grid;
  gap: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--paper-line);
}
.version-picker {
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 1;
  min-width: 160px;
}
.version-select {
  flex: 1;
  min-width: 120px;
}
</style>
