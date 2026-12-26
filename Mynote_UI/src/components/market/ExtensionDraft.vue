<script setup lang="ts">
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { extensionApi, type ExtensionTool } from '@/api/extensions'

const props = defineProps<{ runtime: 'js' | 'mcp' }>()
const emit = defineEmits<{ saved: [] }>()
const busy = ref(false)
const file = ref<File>()
const input = ref<HTMLInputElement>()
const endpoint = ref('')
const tools = ref<ExtensionTool[]>([])
const selected = ref<string[]>([])
const metadata = reactive({ id: '', name: '', description: '', version: '1.0.0' })
watch(endpoint, () => { tools.value = [] })
watch(() => props.runtime, () => {
  tools.value = []
  selected.value = []
})

function selectZip() {
  const chosen = input.value?.files?.[0]
  file.value = undefined
  if (!chosen) return
  if (!/\.zip$/i.test(chosen.name) || chosen.size > 524288) {
    if (input.value) input.value.value = ''
    ElMessage.warning('请使用不超过 512 KiB 的 ZIP 文件')
    return
  }
  file.value = chosen
}

async function submit() {
  if (busy.value) return
  busy.value = true
  try {
    if (props.runtime === 'js') {
      if (!file.value) return
      await extensionApi.upload(file.value)
      if (input.value) input.value.value = ''
      file.value = undefined
    } else if (!tools.value.length) {
      tools.value = await extensionApi.discover(endpoint.value)
      for(const t of tools.value){
        t.outputs=[{key:'text',source:'text',label:'文本回复',type:'text',open:false}]
        for(const [key,f] of Object.entries(t.outputSchema?.properties??{})){
          const type=({string:'text',integer:'number',number:'number',boolean:'boolean',array:'list'} as Record<string,string>)[f.type??'']
          if(type&&key!=='text')t.outputs.push({key,source:key,label:f.title||key,type,open:false})
        }
      }
      selected.value = tools.value.slice(0, 32).map(t => t.name)
      if (!tools.value.length) ElMessage.warning('这个服务没有可用的工具')
      return
    } else {
      if (selected.value.length < 1 || selected.value.length > 32) {
        ElMessage.warning('请选择 1 到 32 个工具')
        return
      }
      await extensionApi.register({
        ...metadata, runtime: 'mcp', permissions: ['network'], endpoint: endpoint.value,
        tools: tools.value.filter(t => selected.value.includes(t.name)).map(t=>({...t,outputs:t.outputs?.filter(f=>f.open)})),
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
    <h2>{{ runtime === 'js' ? '上传 JavaScript 插件' : '连接 MCP 服务' }}</h2>
    <fieldset :disabled="busy">
      <template v-if="runtime === 'js'">
        <p class="muted">ZIP 根目录需有 manifest.json 与 index.js，入口为 function run(ctx)。压缩包上限 512 KiB。完整写法见上方「查看示例」。</p>
        <label class="file">
          <span class="btn btn--sm">选择 ZIP</span>
          <input ref="input" type="file" accept=".zip" aria-label="上传插件压缩包" @change="selectZip" />
          <span>{{ file ? file.name : '尚未选择文件' }}</span>
        </label>
      </template>
      <template v-else>
        <label>服务器地址
          <input v-model.trim="endpoint" required type="url" class="field" placeholder="https://example.com/mcp" />
        </label>
        <p class="muted">填写管理员已允许的服务地址。地址仅用于发现工具，不会随定义发布。安装后请在服务连接中单独绑定。</p>
        <template v-if="tools.length">
          <div class="tool-list">
            <strong>发现 {{ tools.length }} 个工具 · 已选 {{ selected.length }} / 32</strong>
            <div v-for="tool of tools" :key="tool.name" class="tool">
              <input v-model="selected" type="checkbox" :value="tool.name" :aria-label="'选择 ' + tool.name"
                :disabled="selected.length >= 32 && !selected.includes(tool.name)" />
              <details>
                <summary>{{ tool.name }} · {{ tool.description }}</summary>
                <pre>{{ JSON.stringify(tool.inputSchema, null, 2) }}</pre>
                <label v-for="f in tool.outputs" :key="f.key"><input v-model="f.open" type="checkbox"> 开放 {{f.key}}
                  <input v-if="f.open" v-model="f.label" class="field" required placeholder="字段名称">
                  <input v-if="f.open" v-model="f.description" class="field" placeholder="说明">
                </label>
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
