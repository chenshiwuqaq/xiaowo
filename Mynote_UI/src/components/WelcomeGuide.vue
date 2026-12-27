<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch, type CSSProperties } from 'vue'
import { useRouter } from 'vue-router'
import { userApi } from '@/api'
import { useUserStore } from '@/stores/user'

const user = useUserStore()
const router = useRouter()
const owner = user.profile!.id
const steps = [
  { target: 'settings', path: '/home', title: '欢迎来到小窝',
    text: '从顶部的「设置」开始，先看看怎样把书写空间调成自己喜欢的样子。' },
  { target: 'types', path: '/settings?section=types', title: '选择笔记类型',
    text: '科研、随笔、小说、生活都已备好。点「新建类型」还能创建自己的分类。' },
  { target: 'plugins', path: '/settings?section=types&type=' + user.profile!.noteTypes.defaultId, title: '给每种笔记配插件',
    text: '编辑类型时勾选需要的插件并保存。切换笔记类型，助手也会切换工具。' },
  { target: 'companion', path: '/settings?section=writing', title: '让 AI 帮你接着写',
    text: '先配置 AI 模型，再到「书写习惯」开启自动联想。停笔后按 Tab 采纳灰字，Esc 忽略。' },
  { target: 'appearance', path: '/settings?section=appearance', title: '调整书写外观',
    text: '在「外观主题」里选字体、拖动滑块预览字号，也可以更换主色和纸张背景。' },
  { target: 'create', path: '/notes', title: '写下第一篇笔记',
    text: '引导结束后，点「新建笔记」，在标题旁选择类型。停笔 3 秒，正文会自动保存。' },
]
const step = computed(() => steps[user.guideStep - 1] ?? steps[0]!)
const last = computed(() => user.guideStep === steps.length)
const dialog = ref<HTMLDialogElement>()
const panel = ref<HTMLElement>()
const saving = ref(false)
const leaving = ref(false)
const error = ref(false)
const highlight = ref<CSSProperties>()
const placement = ref<CSSProperties>()
const above = ref(false)
const clamp = (v: number, min: number, max: number) => Math.max(min, Math.min(max, v))

// 目标与说明都按视口定位。空间不足时只显示说明，避免遮住操作按钮。
function position() {
  const card = panel.value
  const rect = target?.getBoundingClientRect()
  if (!card || !rect || !rect.width || leaving.value) {
    highlight.value = placement.value = undefined
    return
  }
  const w = window.innerWidth
  const h = window.innerHeight
  const gap = 22
  const roomAbove = rect.top
  const roomBelow = h - rect.bottom
  above.value = roomAbove > roomBelow
  if (rect.bottom <= 0 || rect.top >= h || Math.max(roomAbove, roomBelow) < card.offsetHeight + gap + 10) {
    highlight.value = placement.value = undefined
    return
  }
  const center = rect.left + rect.width / 2
  const left = clamp(center - card.offsetWidth / 2, 12, w - card.offsetWidth - 12)
  const top = above.value ? rect.top - card.offsetHeight - gap : rect.bottom + gap
  placement.value = {
    left: left + 'px', top: top + 'px',
    '--arrow': clamp(center - left, 24, card.offsetWidth - 24) + 'px',
  }
  highlight.value = {
    left: rect.left - 6 + 'px', top: rect.top - 6 + 'px',
    width: rect.width + 12 + 'px', height: rect.height + 12 + 'px',
  }
}

let target: HTMLElement | null = null
const resize = new ResizeObserver(position)
const changes = new MutationObserver(findTarget)
function findTarget() {
  const el = document.querySelector<HTMLElement>(`[data-guide="${step.value.target}"]`)
  if (!el || el === target) return
  target = el
  resize.observe(el)
  centerTarget()
}
function centerTarget() {
  if (step.value.target !== 'settings') target?.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' })
  position()
}

// 页面过渡和异步插件列表完成后再绑定实际控件，避免用固定延时猜测加载时间。
async function showStep() {
  changes.disconnect()
  if (target) resize.unobserve(target)
  target = null
  position()
  const current = step.value
  if (router.currentRoute.value.fullPath !== current.path) await router.replace(current.path)
  await nextTick()
  if (!panel.value || step.value !== current) return
  panel.value.focus({ preventScroll: true })
  changes.observe(document.querySelector('.shell')!, { childList: true, subtree: true })
  findTarget()
}

function pause() {
  user.guideStep = 0
}
async function move(to: number) {
  if (saving.value || to < 0 || to > steps.length) return
  saving.value = true
  error.value = false
  try {
    const saved = await userApi.moveGuide(to)
    if (user.profile?.id !== owner) return
    user.guideStep = saved
    if (saved) await showStep()
  } catch {
    error.value = true
  } finally {
    saving.value = false
  }
}

function toggleExit() {
  if (saving.value) return
  leaving.value = !leaving.value
  void nextTick(() => panel.value?.focus({ preventScroll: true }))
}

function navigate(event: KeyboardEvent) {
  if (leaving.value || event.altKey || event.metaKey || event.ctrlKey) return
  if (event.key === 'ArrowRight' && !last.value) void move(user.guideStep + 1)
  if (event.key === 'ArrowLeft' && user.guideStep > 1) void move(user.guideStep - 1)
}

watch(leaving, position, { flush: 'post' })
onMounted(() => {
  dialog.value?.showModal()
  resize.observe(panel.value!)
  window.addEventListener('resize', centerTarget)
  document.addEventListener('scroll', position, true)
  document.addEventListener('animationend', position)
  document.addEventListener('transitionend', position)
  void showStep()
})
onBeforeUnmount(() => {
  changes.disconnect()
  resize.disconnect()
  window.removeEventListener('resize', centerTarget)
  document.removeEventListener('scroll', position, true)
  document.removeEventListener('animationend', position)
  document.removeEventListener('transitionend', position)
  dialog.value?.close()
})
</script>

<template>
  <dialog ref="dialog" aria-labelledby="guide-title" aria-describedby="guide-text"
    :class="{ dim: !highlight }" @cancel.prevent="toggleExit" @keydown="navigate">
    <div v-if="highlight" class="spot" :style="highlight" aria-hidden="true" />
    <section ref="panel" tabindex="-1" autofocus :style="placement"
      :class="{ centered: !placement, above }">
      <header>
        <strong>小窝入门 · {{ user.guideStep }} / {{ steps.length }}</strong>
        <button v-if="!leaving" type="button" :disabled="saving" class="skip" @click="toggleExit">跳过引导</button>
      </header>
      <div class="progress" aria-hidden="true">
        <i v-for="n in steps.length" :key="n" :class="{ reached: n <= user.guideStep }" />
      </div>
      <div aria-live="polite">
        <h2 id="guide-title">{{ leaving ? '要先离开引导吗？' : step.title }}</h2>
        <p id="guide-text">{{ leaving ? '选「稍后继续」，刷新或重新登录会回到这一步。确认跳过后不再提示。' : step.text }}</p>
      </div>
      <p v-if="error" role="alert">进度未保存，请重试或<button class="skip" @click="pause">稍后继续</button>。</p>
      <footer v-if="leaving">
        <button class="btn btn--ghost" :disabled="saving" @click="move(0)">确认跳过</button>
        <button class="btn" :disabled="saving" @click="pause">稍后继续</button>
        <button class="btn btn--primary" :disabled="saving" @click="toggleExit">返回引导</button>
      </footer>
      <footer v-else>
        <button class="btn" :disabled="saving || user.guideStep === 1" @click="move(user.guideStep - 1)">← 上一步</button>
        <button class="btn btn--primary" :disabled="saving" @click="move(last ? 0 : user.guideStep + 1)">
          {{ last ? '完成引导' : '下一步 →' }}
        </button>
      </footer>
    </section>
  </dialog>
</template>

<style scoped>
:global(body:has(dialog[open] .spot)), :global(body:has(dialog.dim[open])) { overflow: hidden; }
dialog {
  position: fixed; inset: 0; width: 100%; height: 100%; max-width: none; max-height: none;
  margin: 0; padding: 0; border: 0; background: transparent; overflow: hidden; color: var(--ink);
  --shade: rgb(32 23 18 / 54%);
}
dialog::backdrop { background: transparent; }
.dim { background: var(--shade); }
.spot {
  position: absolute; border-radius: 12px; border: 2px solid var(--brand-base);
  box-shadow: 0 0 0 2px var(--paper-surface), 0 0 0 200vmax var(--shade);
}
section {
  position: absolute; width: min(356px, calc(100% - 24px)); outline: none;
  padding: 18px 20px; border-radius: 18px; background: var(--paper-surface); box-shadow: var(--sh-3);
}
.centered { top: 50%; left: 50%; transform: translate(-50%, -50%); max-height: 94dvh; overflow: auto; }
section:not(.centered)::before {
  content: ''; position: absolute; width: 16px; height: 16px; background: inherit;
  left: var(--arrow); top: -8px; transform: translateX(-50%) rotate(45deg);
}
section.above:not(.centered)::before { top: auto; bottom: -8px; }
header, footer, .progress { display: flex; align-items: center; gap: 8px; }
header { justify-content: space-between; font-size: 12px; color: var(--brand-text); }
.skip { padding: 3px; background: none; border: 0; color: var(--ink-2); font-size: 12px; cursor: pointer; }
.skip:hover { color: var(--brand-text); text-decoration: underline; }
.progress { margin: 8px 0 14px; gap: 4px; }
i { flex: 1; height: 3px; background: var(--paper-line); border-radius: 2px; }
.reached { background: var(--brand-base); }
h2 { font-size: 18px; }
p { margin-top: 6px; font-size: 14px; line-height: 1.65; color: var(--ink-2); }
footer { margin-top: 16px; justify-content: flex-end; flex-wrap: wrap; }
.btn { padding: 0 12px; }
</style>
