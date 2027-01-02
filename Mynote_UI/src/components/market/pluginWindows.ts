import { inject, markRaw, provide, ref, shallowRef, type InjectionKey } from 'vue'
import type { Release } from '@/api/extensions'
import { pluginPages, type NoteContext } from '../notes/pluginPages'

export interface PluginWindowState {
  release: Release
  pages: string[]
  collapsed: boolean
  multiple: boolean
  order: number
  manageRequest: number
}

function createWindows() {
  const items = ref<PluginWindowState[]>([])
  const insert = shallowRef<(text: string) => void>()
  const find = (id: number) => items.value.find(w => w.release.id === id)
  function close(id: number) {
    const item = find(id)
    if (!item) return
    focus(item)
    items.value = items.value.filter(w => w.release.id !== id)
  }
  function focus(item: PluginWindowState) {
    for (const other of items.value) {
      if (other.order > item.order) other.order--
    }
    item.order = items.value.length
  }
  function open(release: Release, context?: NoteContext, manage = false) {
    const pages = pluginPages(release, context)
    if (!pages.length) return
    const existing = find(release.id)
    if (existing) {
      existing.collapsed = false
      existing.pages = pages
      existing.multiple = !!context?.multiple
      if (manage) existing.manageRequest++
      focus(existing)
      return
    }
    items.value.push({
      release: markRaw({ ...release }), pages, multiple: !!context?.multiple, collapsed: false,
      order: items.value.length + 1, manageRequest: manage ? 1 : 0,
    })
  }
  function leaveContext() {
    for (const item of items.value) {
      const pages = pluginPages(item.release)
      if (!pages.length) close(item.release.id)
      else item.pages = pages
    }
  }
  function reconcile(releases: Release[]) {
    for (const { release } of items.value) {
      if (!releases.some(r => r.id === release.id && r.installed && r.enabled)) close(release.id)
    }
  }
  return { items, insert, find, open, close, focus, leaveContext, reconcile }
}

const key: InjectionKey<ReturnType<typeof createWindows>> = Symbol('pluginWindows')
export function providePluginWindows() {
  const windows = createWindows()
  provide(key, windows)
  return windows
}
// The Windows client uses the same page components with its own navigation.
export const usePluginWindows = () => inject(key, null)
