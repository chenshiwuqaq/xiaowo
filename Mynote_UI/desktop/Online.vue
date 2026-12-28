<script setup lang="ts">
import { ref, onBeforeUnmount, onMounted } from 'vue'
import { Channel, invoke } from '@tauri-apps/api/core'
import type { DesktopRepository } from './repository'

const props = defineProps<{ repo: DesktopRepository; pluginsFirst?: boolean }>()
const tab = ref('assistant'),
  issue = ref(''),
  question = ref(''),
  answer = ref('')
const ai = ref<{ configured: boolean; model?: string }>()
const plugins = ref<{ name: string; description: string; installed: boolean; enabled: boolean }[]>()
const running = ref(false)
let generation = 0
async function load(target: string) {
  tab.value = target
  issue.value = ''
  try {
    if (target === 'assistant' && !ai.value) ai.value = await props.repo.call('assistant')
    if (target === 'extensions' && !plugins.value) plugins.value = await props.repo.call('extensions')
  } catch (e) {
    issue.value = String(e)
  }
}
async function web(page: string) {
  try {
    await props.repo.call('web', { page })
  } catch (e) {
    issue.value = String(e)
  }
}
async function ask() {
  if (running.value || !question.value.trim()) return
  const version = ++generation
  const channel = new Channel<string>()
  channel.onmessage = (delta) => {
    if (version === generation) answer.value += delta
  }
  issue.value = ''
  answer.value = ''
  running.value = true
  try {
    await invoke('chat', { session: props.repo.session, question: question.value, channel })
  } catch (e) {
    if (version === generation) issue.value = String(e)
  } finally {
    if (version === generation) running.value = false
  }
}
function stop() {
  if (!running.value) return
  generation++
  running.value = false
  void props.repo.call('cancel').catch(() => {})
}
onBeforeUnmount(stop)
onMounted(() => void load(props.pluginsFirst ? 'extensions' : 'assistant'))
</script>
<template>
  <h2>在线工具</h2>
  <button :class="{ active: tab === 'assistant' }" @click="load('assistant')">AI 助手</button>
  <button :class="{ active: tab === 'extensions' }" @click="load('extensions')">插件</button>
  <button @click="web('notes')">网页版笔记 ↗</button>
  <button @click="web('settings')">账号与设置 ↗</button>
  <p v-if="issue" role="alert">{{ issue }}</p>
  <template v-if="tab === 'assistant'">
    <template v-if="ai?.configured">
      <p>
        向
        {{ ai.model }}
        单独提问。只发送下方问题，服务端会记录会话。调用可能计费，停止接收无法撤回已发送的请求。
      </p>
      <textarea v-model="question" rows="4" maxlength="2000" placeholder="输入问题，当前笔记不会自动发送" />
      <button v-if="running" @click="stop">停止接收</button>
      <button v-else class="primary" :disabled="!question.trim()" @click="ask">发送问题</button>
      <pre v-if="answer">{{ answer }}</pre>
    </template>
    <p v-else-if="ai">此账号尚未配置模型。可前往「账号与设置」配置，完成后重新打开本窗口。</p>
    <p v-else-if="!issue">正在读取模型状态…</p>
  </template>
  <template v-else>
    <p>安装、管理和执行插件请在网页端操作。浏览器需要单独登录。</p>
    <button @click="web('market')">打开插件市场 ↗</button>
    <p v-if="!plugins && !issue">正在加载插件…</p>
    <p v-else-if="plugins?.length === 0">暂无可用插件</p>
    <section v-for="(p, i) in plugins" :key="i">
      <hr />
      <strong>{{ p.name }}</strong> · {{ p.installed ? (p.enabled ? '已启用' : '已停用') : '未安装' }}
      <p>{{ p.description }}</p>
    </section>
  </template>
</template>
