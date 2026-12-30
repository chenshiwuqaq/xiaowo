<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { Channel, invoke } from '@tauri-apps/api/core'
import { ElMessage } from 'element-plus'
import { Download } from '@element-plus/icons-vue'

type Release = { version: string; notes: string; size: number }
const props = defineProps<{ prepare: (install: () => Promise<void>) => Promise<void> }>()
const available = ref<Release>()
const checking = ref(false)
const progress = ref(0)
const installing = ref(false)
const problem = ref('')
const dialog = ref<HTMLDialogElement>()
const status = computed(() => progress.value === 100 ? '正在校验并重启…'
  : progress.value ? '正在下载 ' + progress.value + '%' : '正在保存笔记并准备下载…')

async function check(silent = false) {
  if (checking.value || installing.value) return
  checking.value = true
  try {
    const result = await invoke<{ available: Release | null }>('check_update', {})
    available.value = result.available ?? undefined
    problem.value = ''
    if (!silent && !available.value) ElMessage.success('已是最新版本')
  } catch (e) {
    if (!silent) ElMessage.warning(String(e))
  } finally {
    checking.value = false
  }
}

async function install() {
  if (!available.value || installing.value || checking.value) return
  const version = available.value.version
  installing.value = true
  progress.value = 0
  problem.value = ''
  try {
    dialog.value?.showModal()
    await props.prepare(async () => {
      const progressChannel = new Channel<number>()
      progressChannel.onmessage = value => { progress.value = value }
      await invoke('install_update', { version, progress: progressChannel })
    })
  } catch (e) {
    problem.value = e instanceof Error ? e.message : String(e)
  } finally {
    dialog.value?.close()
    installing.value = false
  }
}

onMounted(() => void check(true))
defineExpose({ check, checking })
</script>

<template>
  <section v-if="available && !installing" class="shared update-notice" role="status">
    <strong><Download /> 栖迟 {{ available.version }} 可更新</strong>
    <p v-if="available.notes">{{ available.notes }}</p>
    <small>约 {{ Math.ceil(available.size / 1048576) }} MB · 保存本机笔记后将重启栖迟</small>
    <p v-if="problem" class="problem" role="alert">{{ problem }}</p>
    <footer>
      <button class="btn btn--ghost" @click="available = undefined">稍后</button>
      <button v-if="problem" class="btn" :disabled="checking" @click="check()">重新检查</button>
      <button class="btn btn--primary" :disabled="checking" @click="install">下载并重启</button>
    </footer>
  </section>
  <dialog ref="dialog" class="shared update-progress" aria-label="更新栖迟" @cancel.prevent>
    <strong aria-live="polite">{{ status }}</strong>
    <progress :value="progress || undefined" max="100" />
    <small>更新期间请保持栖迟打开</small>
  </dialog>
</template>

<style scoped>
.update-notice, .update-progress {
  width: 366px;
  padding: 20px;
  background: var(--paper-page);
  color: var(--ink);
  border: 1px solid var(--paper-line);
  border-radius: var(--r-lg);
  box-shadow: 0 10px 38px #28190924;
}
.update-notice {
  position: fixed;
  bottom: 22px;
  right: 22px;
  z-index: 2100;
  max-height: 78vh;
  overflow: auto;
}
strong, footer { display: flex; align-items: center; gap: 8px; }
strong { font-size: 16px; }
svg { width: 20px; color: var(--brand-text); }
p { margin: 10px 0; white-space: pre-line; overflow-wrap: anywhere; }
.problem { color: var(--brand-text); }
small { display: block; margin-top: 8px; color: var(--ink-2); }
footer { justify-content: flex-end; margin-top: 16px; }
.update-progress::backdrop { background: #25160650; }
progress { width: 100%; margin: 16px 0 4px; accent-color: var(--brand-base); }
</style>
