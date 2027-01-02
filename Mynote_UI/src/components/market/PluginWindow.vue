<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElNotification } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { usePluginWindows, type PluginWindowState } from './pluginWindows'
import PluginPage from './PluginPage.vue'

const props = defineProps<{ item: PluginWindowState; index: number }>()
const windows = usePluginWindows()!
const { release } = props.item
const panel = ref<HTMLElement>()
const hasNew = ref(false)
const expired = ref(false)
const preference = 'plugin-auto-expand:' + useUserStore().profile?.id + ':' + release.id
const autoExpand = ref(false)
try { autoExpand.value = localStorage.getItem(preference) === '1' } catch { /* session only */ }
watch(autoExpand, value => {
  try { localStorage.setItem(preference, value ? '1' : '0') } catch { /* session only */ }
})
const editor = computed(() => !!windows.insert.value && !props.item.multiple)
let notification: ReturnType<typeof ElNotification> | undefined
function expand() {
  props.item.collapsed = false
  windows.focus(props.item)
}
function arrival() {
  if (autoExpand.value) expand()
  notification?.close()
  notification = ElNotification({
    title: 'QQ 邮箱有新邮件', message: '点击打开插件浮窗', duration: 5000,
    position: 'bottom-right', onClick: expand,
  })
}
function close() { windows.close(release.id) }

const left = ref(8)
const top = ref(76 + props.index * 60)
let moved = false
function place(x: number, y: number) {
  const el = panel.value
  if (!el) return
  left.value = Math.max(8, Math.min(x, window.innerWidth - el.offsetWidth - 8))
  top.value = Math.max(8, Math.min(y, window.innerHeight - el.offsetHeight - 8))
}
function fit() {
  if (!moved) {
    place(window.innerWidth - (panel.value?.offsetWidth ?? 0) - 20 - props.index * 24, 76 + props.index * 60)
  } else place(left.value, top.value)
}
let drag: { x: number; y: number } | undefined
function start(event: PointerEvent) {
  if (event.button !== 0 || (event.target as HTMLElement).closest('button')) return
  const rect = panel.value!.getBoundingClientRect()
  drag = { x: event.clientX - rect.left, y: event.clientY - rect.top }
  const handle = event.currentTarget as HTMLElement
  handle.setPointerCapture(event.pointerId)
}
function move(event: PointerEvent) {
  if (!drag) return
  moved = true
  place(event.clientX - drag.x, event.clientY - drag.y)
}
onMounted(() => {
  fit()
  window.addEventListener('resize', fit)
})
watch(() => props.item.collapsed, fit, { flush: 'post' })
onBeforeUnmount(() => {
  notification?.close()
  window.removeEventListener('resize', fit)
})
</script>

<template>
  <aside ref="panel" class="plugin-window" :class="{ folded: item.collapsed }"
    :style="{ left: left + 'px', top: top + 'px', zIndex: 100 + item.order }"
    :aria-label="release.manifest.name" @pointerdown.capture="windows.focus(item)" @focusin="windows.focus(item)">
    <header @pointerdown="start" @pointermove="move" @lostpointercapture="drag = undefined">
      <svg viewBox="0 0 12 16" width="12" height="16" fill="currentColor" aria-hidden="true">
        <circle v-for="i in 6" :key="i" :cx="i%2 ? 3 : 9" :cy="3 + Math.floor((i-1)/2)*5" r="1.2"/>
      </svg>
      <strong>{{ release.manifest.name }}</strong>
      <small v-if="expired">需重新连接</small>
      <small v-else-if="hasNew">新邮件</small>
      <button class="btn btn--sm" :aria-expanded="!item.collapsed" :aria-label="item.collapsed ? '展开插件' : '收起插件'"
        @click="item.collapsed = !item.collapsed">{{ item.collapsed ? '＋' : '−' }}</button>
      <button class="btn btn--sm" aria-label="关闭插件" title="关闭插件并停止提醒" @click="close">×</button>
    </header>
    <div v-show="!item.collapsed" class="content">
      <PluginPage :release="release" :pages="item.pages" :editor="editor" floating :manage="item.manageRequest"
        v-model:auto-expand="autoExpand" @arrival="arrival" @new-mail="hasNew = $event"
        @reconnect="expired = $event" @insert="windows.insert.value?.($event)" @close="close" />
    </div>
  </aside>
</template>

<style scoped>
.plugin-window {
  position: fixed;
  display: flex;
  flex-direction: column;
  width: min(510px, 100vw - 16px);
  height: min(740px, 100dvh - 96px);
  border-radius: var(--r-lg);
  overflow: hidden;
  background: var(--paper-surface);
  border: 1px solid var(--brand-line);
  box-shadow: var(--sh-3), 0 12px 48px #40240c1f;
}
.folded { height: auto; width: min(286px, 100vw - 16px) }
header { display: flex; align-items: center; flex: none; gap: 8px; padding: 10px 12px; background: var(--brand-soft);
  border-bottom: 1px solid var(--brand-line); user-select: none; touch-action: none; cursor: grab }
header:active { cursor: grabbing }
svg { color: var(--ink-3) }
strong { flex: 1; font-size: 15px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap }
button { width: 30px; height: 30px; font-size: 17px; padding: 0 }
small { font-size: 12px; color: var(--brand-text); font-weight: 600 }
.content { min-height: 0; overflow: auto; overscroll-behavior: contain }
@media (max-width: 600px) {
  .plugin-window:not(.folded) { height: calc(100dvh - 16px) }
}
</style>
