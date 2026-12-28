import { diffArrays } from 'diff'

export type Fields = {
  title: string
  content: string
  folderId: string
  noteType: number
  tagNames: string[]
  top: boolean
  deleted: boolean
}
export type Choice = 'local' | 'remote' | 'both'
export type Dispute = { field: string; base: string; local: string; remote: string }
type Edit = { start: number; end: number; value: string; side: Choice }

function edits(base: string[], target: string[], side: Choice) {
  const changes = diffArrays(base, target, { timeout: 150, maxEditLength: 4096 })
  if (!changes) throw Error('diff budget')
  let at = 0
  const list: Edit[] = []
  for (const c of changes) {
    if (!c.added && !c.removed) {
      at += c.count
      continue
    }
    let e = list.at(-1)
    if (!e || e.end !== at) {
      e = { start: at, end: at, value: '', side }
      list.push(e)
    }
    if (c.removed) e.end = at += c.count
    else e.value += c.value.join('')
  }
  return list
}

function blocks(text: string) {
  const result: string[] = []
  let fence = '',
    block = ''
  for (const line of text.match(/[^\n]*\n|[^\n]+$/g) ?? []) {
    const token = line.trim().match(/^(~{3,}|\x60{3,}|\$\$)/)?.[0]
    if (!fence && token) {
      if (block) result.push(block)
      block = line
      fence = token
    } else if (fence) {
      block += line
      if (line.trim() === fence) {
        result.push(block)
        block = fence = ''
      }
    } else if (!line.trim()) {
      if (block) result.push(block)
      block = ''
      result.push(line)
    } else block += line
  }
  if (block) result.push(block)
  return result
}

const structural = /^\s*(?:~{3}|\x60{3}|\$\$|#{1,6}\s|>|[-+*]\s|\d+[.)]\s|\[.+?\]:|<)|\|/m
const segmenter = new Intl.Segmenter('zh', { granularity: 'grapheme' })
function chars(text: string) {
  // 相邻数字视为一个值，避免把 20 → 30 和 20 → 25 拼成 35。
  const tokens: string[] = []
  for (const { segment } of segmenter.segment(text)) {
    if (/^\d$/.test(segment) && /^\d+$/.test(tokens.at(-1) ?? '')) tokens[tokens.length - 1] += segment
    else tokens.push(segment)
  }
  return tokens
}

export function mergeText(
  b: string,
  l: string,
  r: string,
  conflict: (b: string, l: string, r: string) => string,
) {
  function combine(b: string, l: string, r: string, fine: boolean): string {
    if (l === r || r === b) return l
    if (l === b) return r
    if (
      fine &&
      (Math.max(b.length, l.length, r.length) > 12000 || [b, l, r].some((t) => structural.test(t)))
    ) {
      return conflict(b, l, r)
    }
    const split = fine ? chars : blocks
    const base = split(b)
    if (!fine) {
      const seen = new Set<string>()
      for (const s of base) {
        const key = s.trim()
        if (key && seen.has(key)) return conflict(b, l, r)
        seen.add(key)
      }
    }
    const changes = [...edits(base, split(l), 'local'), ...edits(base, split(r), 'remote')].sort(
      (x, y) => x.start - y.start || x.end - y.end,
    )
    let p = 0,
      out = ''
    for (let i = 0; i < changes.length; ) {
      const first = changes[i++]!
      const group = [first]
      let end = first.end
      while (i < changes.length) {
        const next = changes[i]!
        if (next.start >= end && !(next.start === first.start && next.end === end)) break
        group.push(next)
        end = Math.max(end, next.end)
        i++
      }
      out += base.slice(p, first.start).join('')
      if (group.length === 1) out += first.value
      else {
        function render(side: Choice) {
          let q = first.start,
            result = ''
          for (const edit of group)
            if (edit.side === side) {
              result += base.slice(q, edit.start).join('') + edit.value
              q = edit.end
            }
          return result + base.slice(q, end).join('')
        }
        const before = base.slice(first.start, end).join('')
        const left = render('local'),
          right = render('remote')
        out +=
          left === right
            ? left
            : fine || !before || !left || !right
              ? conflict(before, left, right)
              : combine(before, left, right, true)
      }
      p = end
    }
    return out + base.slice(p).join('')
  }
  const normalize = (s: string) => s.replace(/\r\n?/g, '\n')
  return combine(normalize(b), normalize(l), normalize(r), false)
}

export function merge(b: Fields, l: Fields, r: Fields, choices: Choice[] = []) {
  const conflicts: Dispute[] = []
  function pick<T>(field: string, base: T, local: T, remote: T): T {
    const i = conflicts.push({ field, base: String(base), local: String(local), remote: String(remote) }) - 1
    if (choices[i] === 'both' && field === '正文') return (String(local) + '\n\n' + String(remote)) as T
    return choices[i] === 'remote' ? remote : local
  }
  function scalar<K extends keyof Fields>(k: K, name: string): Fields[K] {
    return l[k] === b[k] ? r[k] : r[k] === b[k] || l[k] === r[k] ? l[k] : pick(name, b[k], l[k], r[k])
  }
  const changed = (v: Fields) =>
    (Object.keys(b) as (keyof Fields)[]).some(
      (k) => k !== 'deleted' && JSON.stringify(b[k]) !== JSON.stringify(v[k]),
    )
  const deleted =
    l.deleted !== r.deleted && changed(l.deleted !== b.deleted ? r : l)
      ? pick('移入回收站', b.deleted, l.deleted, r.deleted)
      : scalar('deleted', '回收状态')
  const tagNames = [...new Set([...l.tagNames, ...r.tagNames])].filter(
    (t) => !b.tagNames.includes(t) || (l.tagNames.includes(t) && r.tagNames.includes(t)),
  )
  let content: string
  const decide = (x: string, y: string, z: string) => pick('正文', x, y, z)
  const start = conflicts.length
  try {
    content = mergeText(b.content, l.content, r.content, decide)
  } catch {
    conflicts.length = start
    content = decide(b.content, l.content, r.content)
  }
  const fields = {
    content,
    deleted,
    tagNames,
    title: scalar('title', '标题'),
    folderId: scalar('folderId', '目录'),
    noteType: scalar('noteType', '类型'),
    top: scalar('top', '置顶'),
  }
  return { fields, conflicts }
}
