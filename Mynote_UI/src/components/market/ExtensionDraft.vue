<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { extensionApi, type ExtensionTool } from '@/api/extensions'

const emit = defineEmits<{ saved: [] }>()
const busy = ref(false)
const runtime = ref<'js' | 'mcp'>('js')
const file = ref<File>()
const input = ref<HTMLInputElement>()
const endpoint = ref('')
const tools = ref<ExtensionTool[]>([])
const selected = ref<string[]>([])
const metadata = reactive({ id: '', name: '', description: '', version: '1.0.0' })
watch(endpoint, () => { tools.value = [] })

function selectZip() {
  const selected = input.value?.files?.[0]
  file.value = undefined
  if (!selected) return
  if (!/\.zip$/i.test(selected.name) || selected.size > 524288) {
    if (input.value) input.value.value = ''
    ElMessage.warning('请使用不超过 512 KiB 的 ZIP 文件')
    return
  }
  file.value = selected
}

async function submit() {
  if (busy.value) return
  busy.value = true
  try {
    if (runtime.value === 'js') {
      if (!file.value) return
      await extensionApi.upload(file.value)
      if (input.value) input.value.value = ''
      file.value = undefined
    } else if (!tools.value.length) {
      tools.value = await extensionApi.discover(endpoint.value)
      selected.value = tools.value.slice(0, 32).map(t => t.name)
      if (!tools.value.length) ElMessage.warning('这个服务没有可用的工具')
      return
    } else {
      if (selected.value.length < 1 || selected.value.length > 32) return ElMessage.warning('请选择 1 到 32 个工具')
      await extensionApi.register({
        ...metadata, runtime: 'mcp', permissions: ['network'], endpoint: endpoint.value,
        tools: tools.value.filter(t => selected.value.includes(t.name)),
      })
      endpoint.value = ''
      Object.assign(metadata, { id: '', name: '', description: '', version: '1.0.0' })
    }
    ElMessage.success('已创建私有版本，可先安装测试，再公开发布')
    emit('saved')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '创建失败')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <form class="draft card" @submit.prevent="submit">
    <div class="draft-nav">
      <h2>新建版本</h2>
      <button v-for="kind in (['js','mcp'] as const)" :key="kind" type="button"
        class="btn btn--sm" :class="{ 'btn--primary': runtime === kind }" :disabled="busy" @click="runtime = kind">
        {{ kind === 'js' ? '上传 ZIP' : '连接 MCP' }}
      </button>
    </div>
    <fieldset :disabled="busy">
      <template v-if="runtime === 'js'">
        <p>ZIP 根目录需有 manifest.json。JavaScript 插件还需 index.js，入口为 function run(ctx)。压缩包上限 512 KiB。</p>
        <label class="file">
          <span class="btn btn--sm">选择 ZIP</span>
          <input ref="input" type="file" accept=".zip" aria-label="上传插件压缩包" @change="selectZip" />
          <span>{{ file ? file.name : '尚未选择文件' }}</span>
        </label>
        <details>
          <summary>查看最小插件示例</summary>
          <strong>manifest.json</strong>
          <pre>{
  "id": "line-counter",
  "name": "行数统计",
  "description": "计算选区中的非空行数",
  "version": "1.0.0",
  "runtime": "js",
  "permissions": ["selection.read"],
  "tools": [{
    "name": "lines",
    "description": "统计选中内容的非空行数",
    "inputSchema": { "type": "object", "properties": {} }
  }]
}</pre>
          <strong>index.js</strong>
          <pre>function run(ctx) {
  const lines = (ctx.selection || '').split('\n')
  const count = lines.filter(line => line.trim()).length
  return { text: '非空行数 ' + count }
}</pre>
        </details>
      </template>
      <template v-else>
        <label>服务器地址
          <input v-model.trim="endpoint" required type="url" class="field" placeholder="https://example.com/mcp" />
        </label>
        <p class="muted">填写管理员已允许的服务地址。发布后其他人能看到该地址，请勿包含令牌或密码。</p>
        <template v-if="tools.length">
          <div class="tool-list">
            <strong>发现 {{ tools.length }} 个工具 · 已选 {{ selected.length }} / 32</strong>
            <div v-for="tool of tools" :key="tool.name" class="tool">
              <input v-model="selected" type="checkbox" :value="tool.name" :aria-label="'选择 ' + tool.name"
                :disabled="selected.length >= 32 && !selected.includes(tool.name)" />
              <details>
                <summary>{{ tool.name }} · {{ tool.description }}</summary>
                <pre>{{ JSON.stringify(tool.inputSchema, null, 2) }}</pre>
              </details>
            </div>
          </div>
          <div class="metadata">
            <label>插件标识
              <input v-model.trim="metadata.id" required class="field" pattern="[a-z][a-z0-9_\-]{0,63}" maxlength="64"
                placeholder="team-tools" title="小写字母开头，允许小写字母、数字、下划线和中划线" />
            </label>
            <label>版本号
              <input v-model.trim="metadata.version" required class="field" pattern="[0-9]+\.[0-9]+\.[0-9]+" placeholder="1.0.0" />
            </label>
            <label>显示名称<input v-model.trim="metadata.name" required class="field" maxlength="100" /></label>
          </div>
          <label>功能说明<textarea v-model.trim="metadata.description" required class="field" maxlength="500" rows="2" /></label>
        </template>
      </template>
      <div class="draft-nav">
        <button class="btn btn--primary" :disabled="busy || (runtime === 'js' && !file)">
          {{ busy ? '处理中…' : runtime === 'mcp' && !tools.length ? '发现工具' : '保存私有版本' }}
        </button>
        <span class="muted">使用相同插件标识和新版本号提交更新。</span>
      </div>
    </fieldset>
  </form>
</template>

<style scoped>
.draft { padding: var(--sp-5); overflow-wrap: anywhere; }
.draft-nav { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
h2 { font-size: 17px; margin-right: 10px; }
fieldset { border: 0; padding: 0; margin: 16px 0 0; display: grid; gap: 12px; min-inline-size: 0; font-size: 13px; }
.metadata { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 190px), 1fr)); gap: 12px; }
.field { display: block; width: 100%; }
.file { position: relative; display: flex; align-items: center; gap: 12px; width: fit-content; cursor: pointer; }
.file input { position: absolute; inset: 0; opacity: 0; width: 100%; cursor: pointer; }
.file:focus-within { outline: 2px solid var(--brand-base); }
summary { cursor: pointer; color: var(--brand-text); }
pre { padding: 12px; background: var(--paper-muted); white-space: pre-wrap; border-radius: var(--r-md); }
.tool { display: flex; gap: 8px; align-items: baseline; }
.tool-list { max-height: 260px; overflow: auto; }
</style>
