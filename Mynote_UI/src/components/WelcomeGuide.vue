<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Collection, Connection, MagicStick, Brush } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'

const emit = defineEmits<{ dismiss: [] }>()
const dialog = ref<HTMLDialogElement>()
const route = useRoute()
const types = useUserStore().profile?.noteTypes
const topics = [
  {
    icon: Collection, title: '笔记类型',
    text: '从科研、随笔、小说、生活中选一种，也可以自建类型。',
    to: { path: '/settings', query: { section: 'types' } },
  },
  {
    icon: Connection, title: '插件配置',
    text: '编辑笔记类型时勾选插件，也能去插件市场安装更多。',
    to: { path: '/settings', query: { section: 'types', type: types?.defaultId } },
  },
  {
    icon: MagicStick, title: 'AI 伴写',
    text: '配好模型，在「书写习惯」开启联想，按 Tab 采纳灰字。',
    to: { path: '/settings', query: { section: 'ai' } },
  },
  {
    icon: Brush, title: '个性化设置',
    text: '在「外观主题」里挑选主色、字体、字号和纸张背景。',
    to: { path: '/settings', query: { section: 'appearance' } },
  },
]

function dismiss() {
  dialog.value?.close()
  emit('dismiss')
}

onMounted(() => dialog.value?.showModal())
watch(() => route.fullPath, dismiss)
</script>

<template>
  <dialog ref="dialog" class="welcome" aria-labelledby="welcome-title" @cancel.prevent="dismiss">
    <header>
      <div>
        <h2 id="welcome-title" tabindex="-1" autofocus>欢迎来到小窝</h2>
        <p>在「书写」里点「新建笔记」，就能开始写了。</p>
      </div>
      <svg class="book" viewBox="0 0 96 80" aria-hidden="true" fill="none" stroke-linejoin="round" stroke-linecap="round">
        <ellipse cx="47" cy="69" rx="36" ry="5" fill="var(--brand-soft-strong)" />
        <g transform="rotate(-10 43 40)">
          <rect x="18" y="13" width="47" height="55" rx="5" fill="var(--brand-deep)" />
          <rect x="20" y="14" width="45" height="51" rx="4" fill="#fff8ed" />
          <path d="M25 61v10l4-3 4 3V60" fill="var(--peach)" />
          <rect x="18" y="9" width="47" height="53" rx="5" fill="var(--brand-base)" />
          <path d="M26 10v51" stroke="var(--brand-deep)" />
          <rect x="33" y="21" width="25" height="14" rx="2" fill="#fff8ed" />
          <path d="M38 26h15m-15 4h9" stroke="var(--brand-base)" />
        </g>
        <g transform="rotate(29 72 43)" stroke="var(--brand-deep)" stroke-width="1.4">
          <path d="M68 23q4-5 8 0v36l-4 9-4-9Z" fill="var(--peach)" />
          <path d="M68 59h8l-4 9Z" fill="#fff8ed" />
          <path d="M68 29h8m-4 2v26" />
        </g>
        <path d="M71 3q0 8 8 8-8 0-8 8 0-8-8-8 8 0 8-8M8 31q0 6 6 6-6 0-6 6 0-6-6-6 6 0 6-6" fill="var(--peach)" />
      </svg>
    </header>
    <nav aria-label="新手引导">
      <RouterLink v-for="topic in topics" :key="topic.title" :to="topic.to" @click="dismiss">
        <span class="symbol" aria-hidden="true"><component :is="topic.icon" /></span>
        <span><strong>{{ topic.title }}</strong><span class="hint">{{ topic.text }}</span></span>
        <svg width="16" height="16" viewBox="0 0 16 16" aria-hidden="true">
          <path d="m6 3 5 5-5 5" fill="none" stroke="currentColor" stroke-width="1.5" />
        </svg>
      </RouterLink>
    </nav>
    <footer>
      <button type="button" class="btn btn--ghost" @click="dismiss">跳过</button>
      <RouterLink class="btn btn--primary" to="/notes" @click="dismiss">去书写 →</RouterLink>
    </footer>
  </dialog>
</template>

<style scoped>
:global(body:has(.welcome[open])) { overflow: hidden; }
.welcome {
  width: min(500px, calc(100vw - 28px));
  max-height: 92dvh;
  padding: 0;
  border: 1px solid var(--paper-line);
  border-radius: var(--r-xl);
  background: var(--paper-surface);
  color: var(--ink);
  box-shadow: var(--sh-3);
  overscroll-behavior: contain;
}
.welcome::backdrop { background: rgb(39 26 18 / 38%); backdrop-filter: blur(3px); }
header, footer { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
header {
  padding: 18px 24px;
  background: linear-gradient(110deg, var(--brand-soft), var(--paper-surface));
}
h2 { font-size: 22px; outline: none; }
p, .hint { display: block; color: var(--ink-2); font-size: 13px; line-height: 1.55; }
p { margin-top: 6px; }
.book { flex: none; width: 86px; }
nav { padding: 8px 12px; }
nav a {
  display: grid;
  grid-template-columns: 36px 1fr 16px;
  gap: 12px;
  align-items: center;
  padding: 12px;
  color: var(--ink-3);
  border-radius: var(--r-md);
}
nav a:hover, nav a:focus-visible { background: var(--brand-soft); color: var(--brand-text); }
strong { color: var(--ink); }
.symbol { display: grid; place-items: center; height: 36px; border-radius: 12px; color: var(--brand-text); background: var(--brand-soft); }
.symbol svg { width: 20px; }
footer { border-top: 1px solid var(--paper-line-soft); padding: 14px 24px 16px; }
footer .btn { height: 38px; }
@media (max-width: 480px) {
  header, footer { padding: 16px; }
  .book { width: 60px; }
  nav { padding: 6px; }
  nav a { padding: 9px; gap: 9px; }
}
</style>
