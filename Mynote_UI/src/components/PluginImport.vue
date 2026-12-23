<script setup lang="ts">
import { ElMessage } from 'element-plus'
import type { AiToolDetail } from '@/api/types'
const examples = Object.values(import.meta.glob<AiToolDetail>('../plugins/*.json', { eager: true, import: 'default' }))
const emit = defineEmits<{ load: [plugin: AiToolDetail] }>()

async function upload(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  try {
    if (file.size > 65536) throw Error('文件不能超过 64 KB')
    const item = JSON.parse(await file.text())
    if (![item?.toolId, item?.name, item?.systemPrompt].every(v => typeof v === 'string' && v.trim()))
      throw Error('请填写 toolId、name 和 systemPrompt')
    emit('load', {
      toolId: item.toolId, name: item.name, systemPrompt: item.systemPrompt,
      description: String(item.description ?? ''), userTemplate: String(item.userTemplate ?? ''),
      renderType: 'text', insertable: item.insertable !== false,
    })
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '插件读取失败')
  }
}
</script>

<template>
  <div class="importer">
    <label class="btn btn--sm">上传插件文件<input hidden type="file" accept=".json" @change="upload" /></label>
    <details>
      <summary>从示例开始 · XW/1 脚本语法</summary>
      <button v-for="e in examples" :key="e.toolId" type="button" class="btn btn--sm"
        :title="e.description" @click="emit('load', e)">{{ e.name }}</button>
      <p>点击示例会填入编辑表单。首行写 #!xw/1，第二行选数据源，之后每行一个步骤。</p>
      <p>note 已保存正文 · selection 选区 · tasks 待办 · outline 大纲 · references 文献 · knowledge 知识卡片</p>
      <p>trim 去空行 · unique 去重 · sort 排序 · reverse 倒序 · number 编号 · keep 关键词 · drop 排除词 · starts 行首 · prefix 前缀 · heading 标题 · take 行数</p>
      <p>ai 指令会调用个人模型。feishu 须放在最后，确认后才发送，仅支持本地数据源，不能与 ai 混用。请勿在插件中写入密钥。</p>
    </details>
  </div>
</template>

<style scoped>
.importer { grid-column: 1 / -1; display: flex; align-items: flex-start; gap: 10px; flex-wrap: wrap; }
details { flex: 1; min-width: 160px; font-size: 13px; line-height: 1.7; }
summary, label { cursor: pointer; }
button { margin: 4px 4px 0 0; }
</style>
