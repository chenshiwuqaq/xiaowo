<script setup lang="ts">
import { computed, ref } from 'vue'
import { del, get, post } from '@/api/http'

const props = defineProps<{ id: number; flush: () => Promise<boolean> }>()
const shared = defineModel<boolean>('shared')
const feedback = ref('')
const dialog = ref<HTMLDialogElement>()
const field = ref<HTMLInputElement>()
const key = ref('')
const busy = ref(false)
const checked = ref(false)
const endpoint = '/note/' + props.id + '/share'
const link = computed(() => new URL('/share#' + key.value, window.location.origin).href)

async function update(action: 'status' | 'enable' | 'disable') {
  if (busy.value) return
  feedback.value = ''
  busy.value = true
  try {
    if (action === 'status') {
      checked.value = false
      dialog.value?.showModal()
      key.value = await get<string>(endpoint)
    } else if (action === 'enable') {
      if (!await props.flush()) {
        feedback.value = '笔记尚未保存成功，请稍后重试'
        return
      }
      if (!dialog.value?.open) return
      key.value = await post<string>(endpoint)
    } else {
      await del(endpoint)
      key.value = ''
      feedback.value = '分享已关闭，原链接已失效'
    }
    shared.value = !!key.value
    checked.value = true
  } catch (error) {
    feedback.value = error instanceof Error ? error.message : '分享操作失败'
  } finally {
    busy.value = false
  }
}

async function copy() {
  try {
    await navigator.clipboard.writeText(link.value)
    feedback.value = '已复制只读链接'
  } catch {
    field.value?.select()
    feedback.value = '请手动复制已选中的链接'
  }
}
</script>

<template>
  <button type="button" class="btn btn--sm" :class="{ 'btn--primary': shared }" @click="update('status')">{{ shared ? '分享中' : '分享' }}</button>
  <dialog ref="dialog" aria-label="分享笔记" class="card share">
    <h3>分享笔记</h3>
    <p>知道链接的任何人都可以免登录阅读标题和正文，包括之后保存的修改。关闭分享或删除笔记后，链接即失效。</p>
    <input v-if="checked && key" ref="field" class="field" aria-label="只读链接" :value="link" readonly @focus="field?.select()" />
    <p v-if="feedback" role="status">{{ feedback }}</p>
    <div>
      <button type="button" class="btn" @click="dialog?.close()">关闭窗口</button>
      <button v-if="!checked" type="button" class="btn" :disabled="busy" @click="update('status')">{{ busy ? '读取中…' : '重试' }}</button>
      <template v-else-if="key">
        <button type="button" class="btn" :disabled="busy" @click="update('disable')">停止分享</button>
        <button type="button" class="btn btn--primary" :disabled="busy" @click="copy">复制链接</button>
      </template>
      <button v-else type="button" class="btn btn--primary" :disabled="busy" @click="update('enable')">开启只读分享</button>
    </div>
  </dialog>
</template>

<style scoped>
.share { margin: auto; width: min(440px, 92vw); color: var(--ink); padding: 24px; }
.share::backdrop { background: rgb(35 27 22 / 35%); }
.share p { margin-block: 14px; font-size: 14px; line-height: 1.8; color: var(--ink-2); }
.share input { width: 100%; font-size: 13px; }
.share div { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 22px; justify-content: flex-end; }
</style>
