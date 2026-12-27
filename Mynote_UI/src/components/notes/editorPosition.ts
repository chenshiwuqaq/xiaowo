import type Vditor from 'vditor'

export function surface(editor: Vditor) {
  return editor.vditor[editor.getCurrentMode()]?.element
}

export function editorRange(root: HTMLElement) {
  const sel = window.getSelection()
  const range = sel?.rangeCount ? sel.getRangeAt(0) : null
  return range && root.contains(range.commonAncestorContainer) ? range : null
}

// 仅在改写时序列化带定位符的副本。定位符从不进入真实 DOM、历史或剪贴板。
export function markdownOffset(editor: Vditor, selection: string, range: Range | null) {
  const root = surface(editor)
  const md = editor.getValue()
  if (!root || !selection) return
  if (root instanceof HTMLTextAreaElement) {
    if (md.startsWith(selection, root.selectionStart)) return root.selectionStart
    return
  }
  if (!range || !root.contains(range.commonAncestorContainer)) return
  const path: number[] = []
  let node = range.startContainer
  while (node !== root && node.parentNode) {
    path.unshift(Array.prototype.indexOf.call(node.parentNode.childNodes, node))
    node = node.parentNode
  }
  const copy = root.cloneNode(true) as HTMLElement
  const start = document.createRange()
  start.setStart(path.reduce<Node>((n, i) => n.childNodes[i]!, copy), range.startOffset)
  const marker = 'XWSELECTION' + Date.now()
  start.insertNode(document.createTextNode(marker))
  const lute = editor.vditor.lute
  const marked = (editor.getCurrentMode() === 'ir'
    ? lute.VditorIRDOM2Md(copy.innerHTML) : lute.VditorDOM2Md(copy.innerHTML)).replace(/\u00a0/g, ' ')
  const offset = marked.indexOf(marker)
  if (offset >= 0 && marked.replace(marker, '') === md && md.startsWith(selection, offset)) return offset
  // Markdown 自动加空格可能改变定位符周围的文字。只有唯一命中才能安全回退。
  const unique = md.indexOf(selection)
  if (unique >= 0 && unique === md.lastIndexOf(selection)) return unique
}

// textarea 的原生光标没有 Range。只在建议返回时测量一次，自动换行和滚动也要算入。
export function textareaCursor(root: HTMLTextAreaElement) {
  const style = getComputedStyle(root)
  const box = root.getBoundingClientRect()
  const mirror = document.createElement('div')
  Object.assign(mirror.style, {
    position: 'fixed', visibility: 'hidden', pointerEvents: 'none', whiteSpace: 'pre-wrap',
    overflowWrap: 'break-word', wordBreak: style.wordBreak, boxSizing: 'border-box',
    fontFamily: style.fontFamily, fontSize: style.fontSize, fontWeight: style.fontWeight,
    fontStyle: style.fontStyle, lineHeight: style.lineHeight, letterSpacing: style.letterSpacing,
    tabSize: style.tabSize, padding: style.padding, width: root.clientWidth + 'px',
    top: box.top + root.clientTop - root.scrollTop + 'px',
    left: box.left + root.clientLeft - root.scrollLeft + 'px',
  })
  const marker = document.createElement('span')
  marker.textContent = '\u200b'
  mirror.append(root.value.slice(0, root.selectionStart), marker)
  document.body.append(mirror)
  const rect = marker.getBoundingClientRect()
  mirror.remove()
  return rect
}

export function caret(editor: Vditor) {
  const root = surface(editor)
  if (!root || document.activeElement !== root || editor.vditor.hint.element.getClientRects().length) return
  if (root instanceof HTMLTextAreaElement) {
    if (root.disabled || root.readOnly || root.selectionStart !== root.selectionEnd) return
    const before = root.value.slice(0, root.selectionStart)
    const after = root.value.slice(root.selectionEnd)
    const line = before.split('\n').pop() || ''
    if (/^\s*(?:[-+*] |\d+[.)] |\|| {4}|\t)/.test(line) || line.includes('|')
      || (before.match(/^\s*(?:\x60{3}|~~~|\$\$)/gm)?.length ?? 0) % 2
      || (line.match(/\x60/g)?.length ?? 0) % 2 || (line.match(/\$/g)?.length ?? 0) % 2) return
    return { root, block: root, offset: root.selectionStart, before, after,
      get rect() { return textareaCursor(root) }, inline: !after.split('\n', 1)[0]?.trim() }
  }
  const range = editorRange(root)
  if (!range?.collapsed || !root.isContentEditable) return
  const node = range.startContainer
  const el = node instanceof Element ? node : node.parentElement
  if (!el || el.closest('li, table, code, [data-type*="code"], [data-type*="math"], .katex, [contenteditable="false"]')
      || el.closest('pre') !== root) return
  const block = el.closest('[data-block], p, h1, h2, h3, h4, h5, h6') ?? root
  const head = range.cloneRange()
  head.selectNodeContents(block)
  head.setEnd(node, range.startOffset)
  const tail = range.cloneRange()
  tail.selectNodeContents(block)
  tail.setStart(node, range.startOffset)
  const prefix = head.toString()
  const suffix = tail.toString()
  let rect = range.getClientRects()[0]
  if (!rect) {
    const last = Array.from(head.getClientRects()).at(-1)
    const bounds = el.getBoundingClientRect()
    rect = last ? new DOMRect(last.right, last.top, 0, last.height)
      : new DOMRect(bounds.left, bounds.top, 0, parseFloat(getComputedStyle(el).lineHeight))
  }
  // 只遍历附近段落，保留段落边界，避免逐键复制整篇长文。
  let before = prefix
  let after = suffix
  let prev = block.previousElementSibling
  let next = block.nextElementSibling
  while (block !== root && prev && before.length < 1200) {
    before = (prev.textContent || '') + '\n' + before
    prev = prev.previousElementSibling
  }
  while (block !== root && next && after.length < 250) {
    after += '\n' + (next.textContent || '')
    next = next.nextElementSibling
  }
  return {
    root, block, offset: prefix.length, before: before.replace(/\u200b/g, ''), after: after.replace(/\u200b/g, ''),
    rect, inline: !suffix.replace(/\u200b/g, '').trim() && rect.width < 2,
  }
}

export type Caret = NonNullable<ReturnType<typeof caret>>

export function insertPlain(editor: Vditor, text: string) {
  if (editor.getCurrentMode() === 'sv') editor.insertValue(text)
  else {
    // insertValue 的富文本参数按 HTML 解析，先编码模型或插件提供的纯文本。
    const span = document.createElement('span')
    span.textContent = text
    editor.insertValue(span.innerHTML)
  }
}
