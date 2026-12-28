import type { Brief } from './repository'

export type Selected = Pick<Brief, 'id' | 'uid' | 'rev' | 'title'>
export type BatchResult = Selected & { error?: string }

export function onPage(rows: Brief[], choices: Selected[]) {
  return choices.filter((n) => rows.some((row) => row.uid === n.uid && row.id === n.id))
}

export async function organize(selected: Selected[], run: (item: Selected) => Promise<void>) {
  const results: BatchResult[] = []
  for (const { id, uid, rev, title } of selected) {
    const item = { id, uid, rev, title }
    try {
      await run(item)
      results.push(item)
    } catch (error) {
      results.push({ ...item, error: String(error) })
    }
  }
  return results
}
