export type Anchor = { uid: string; rev: number; content: string; selection: string; offset?: number }
export type Proposal = { original?: string; text: string }
export function reviewedText(
  anchor: Anchor,
  current: Pick<Anchor, 'uid' | 'rev' | 'content'>,
  proposal: Proposal,
) {
  if (anchor.uid !== current.uid || anchor.rev !== current.rev || anchor.content !== current.content)
    throw Error('当前稿已变化，请复制结果后重新比较')
  if (!proposal.text.trim()) throw Error('结果为空')
  if (proposal.original === undefined)
    return (
      current.content +
      (current.content.endsWith('\n\n') ? '' : current.content.endsWith('\n') ? '\n' : '\n\n') +
      proposal.text +
      '\n'
    )
  const { offset, selection, content } = anchor
  if (
    !selection ||
    selection !== proposal.original ||
    offset == null ||
    offset < 0 ||
    !content.startsWith(selection, offset)
  )
    throw Error('无法确认原选区位置，请复制结果')
  return content.slice(0, offset) + proposal.text + content.slice(offset + selection.length)
}
export function diagramIds(rows: { title: string; serverId?: number | null; deleted: boolean }[]) {
  const missing = rows.filter((n) => n.deleted || !n.serverId)
  if (!rows.length || missing.length)
    throw Error(
      '请选择已同步且未回收的笔记。未满足条件的笔记有 ' +
        missing
          .map((n) => (n.title || '未命名') + (n.deleted ? '（已回收）' : '（没有云端编号）'))
          .join('、'),
    )
  return rows.map((n) => n.serverId!)
}
