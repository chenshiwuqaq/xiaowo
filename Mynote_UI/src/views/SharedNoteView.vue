<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { marked } from 'marked'
import DOMPurify from 'dompurify'
import { post, getCode, CODE } from '@/api/http'

const route = useRoute()
const article = ref<{ title: string; html: string }>()
const error = ref('')

function render(content: string) {
  const fragment = DOMPurify.sanitize(marked.parse(content, { async: false }), {
    RETURN_DOM_FRAGMENT: true,
    ALLOWED_TAGS: ['p', 'br', 'hr', 'strong', 'b', 'em', 'i', 'del', 's', 'mark', 'blockquote',
      'h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'a', 'img', 'pre', 'code', 'ol', 'ul', 'li',
      'table', 'thead', 'tbody', 'tr', 'th', 'td', 'sup', 'sub'],
    ALLOWED_ATTR: ['href', 'src', 'alt', 'title', 'start'],
    ALLOW_DATA_ATTR: false,
  })
  for (const link of fragment.querySelectorAll('a')) {
    if (!/^https?:\/\//i.test(link.getAttribute('href') || '')) link.removeAttribute('href')
    link.rel = 'noopener noreferrer nofollow'
    link.target = '_blank'
  }
  for (const image of fragment.querySelectorAll('img')) {
    if (!/^https?:\/\//i.test(image.getAttribute('src') || '') &&
        !(image.src && new URL(image.src).origin === location.origin && new URL(image.src).pathname.startsWith('/upload/'))) {
      image.removeAttribute('src')
    }
    image.referrerPolicy = 'no-referrer'
    image.loading = 'lazy'
  }
  const root = document.createElement('div')
  root.append(fragment)
  return root.innerHTML
}

watch(() => route.hash, async (hash, _, cleanup) => {
  const request = new AbortController()
  cleanup(() => request.abort())
  article.value = undefined
  error.value = ''
  try {
    const data = await post<{ title: string; content: string }>('/shared-note', { key: hash.slice(1) }, { signal: request.signal })
    if (!request.signal.aborted) article.value = { title: data.title, html: render(data.content || '') }
  } catch (e) {
    if (!request.signal.aborted) error.value = getCode(e) === CODE.NOT_FOUND
      ? '链接无效或分享已停止' : '暂时无法读取，请稍后刷新重试'
  }
}, { immediate: true })
</script>

<template>
  <main class="reader">
    <header><img src="@/assets/qichi.svg" width="28" height="28" alt="" />栖迟<span>只读分享</span></header>
    <article v-if="article">
      <h1>{{ article.title || '无题' }}</h1>
      <div class="prose" v-html="article.html" />
    </article>
    <p v-else role="status">{{ error || '正在打开笔记…' }}</p>
  </main>
</template>

<style scoped>
.reader {
  width: min(100%, 800px);
  min-width: 0;
  margin: 0 auto;
  padding: clamp(24px, 6vw, 60px) clamp(20px, 5vw, 44px);
  overflow-wrap: anywhere;
}
header { display: flex; align-items: center; gap: 10px; color: var(--brand-text); font-weight: 600; }
header span { margin-left: auto; font-size: 13px; font-weight: 400; color: var(--ink-3); }
article, .reader > p { margin-top: 32px; padding-top: 32px; border-top: 1px solid var(--paper-line); }
h1 { font: bold clamp(26px, 5vw, 38px)/1.45 'Songti SC', SimSun, serif; margin-bottom: 32px; }
.prose { font-size: 17px; line-height: 1.95; }
.prose :deep(p), .prose :deep(pre), .prose :deep(blockquote), .prose :deep(table) { margin: 1em 0; }
.prose :deep(ul), .prose :deep(ol) { padding-left: 1.6em; list-style: revert; }
.prose :deep(blockquote) { border-left: 3px solid var(--brand-line); padding-left: 1em; color: var(--ink-2); }
.prose :deep(pre) { overflow: auto; padding: 16px; border-radius: var(--r-md); background: var(--paper-raised); }
.prose :deep(img) { max-width: 100%; height: auto; }
.prose :deep(a[href]) { color: var(--brand-text); text-decoration: underline; }
.prose :deep(table) { display: block; overflow-x: auto; border-collapse: collapse; }
.prose :deep(td), .prose :deep(th) { border: 1px solid var(--paper-line); padding: 4px 12px; }
</style>
