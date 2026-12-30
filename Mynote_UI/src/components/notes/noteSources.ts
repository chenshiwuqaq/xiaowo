import type { NoteSource, PreparedNote } from '@/api/types'

export function source(n: PreparedNote): NoteSource {
  return n.content === undefined
    ? { id: n.id, revision: n.revision }
    : { title: n.title || '无标题笔记', content: n.content }
}

// 本机稿只在用户即将发送时读取，先在本机限制传输量。逐篇改写始终保留原文。
export function draftText(text: string, rewrite: boolean, count: number) {
  if (rewrite) {
    if (text.length > 60000) throw Error('单篇超过 6 万字符，请分段改写')
    return text
  }
  const limit = Math.min(60000, Math.floor(240000 / count))
  if (text.length <= limit) return text
  const marker = '…[省略]…'
  let head = Math.floor((limit - marker.length) * 0.6)
  let tail = text.length - (limit - marker.length - head)
  if (/[\uD800-\uDBFF]/.test(text.charAt(head - 1))) head--
  if (/[\uDC00-\uDFFF]/.test(text.charAt(tail))) tail++
  return text.slice(0, head) + marker + text.slice(tail)
}
