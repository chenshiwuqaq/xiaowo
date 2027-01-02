import type { Release } from '@/api/extensions'

export interface NoteContext {
  noteId: number | null
  selection: string
  multiple: boolean
}

// Only the declared public entries can open a page. Workflow pickers have their own consent flow.
export function pluginPages(release: Release, context?: NoteContext, includeLibrary = true) {
  if (!release.installed || !release.enabled || !release.manifest.platform) return []
  const pages = new Set<string>()
  for (const entry of release.manifest.platform.entries) {
    if (entry.surface === 'library' && includeLibrary) pages.add(entry.page)
    if (!context) continue
    if (entry.surface === 'toolbar' && (context.multiple
      ? entry.context === 'multiple'
      : context.noteId && entry.context === 'note')) pages.add(entry.page)
    if (entry.surface === 'selection' && !context.multiple && context.noteId && context.selection.trim())
      pages.add(entry.page)
  }
  return [...pages]
}
