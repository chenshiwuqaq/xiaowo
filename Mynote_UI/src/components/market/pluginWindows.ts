import { inject, markRaw, provide, ref, shallowRef, type InjectionKey } from 'vue'
import { extensionApi, type Release } from '@/api/extensions'
import { ElMessage } from 'element-plus'
import { pluginPages, type NoteContext } from '../notes/pluginPages'

export interface PluginWindowState {
  release: Release
  pages: string[]
  collapsed: boolean
  multiple: boolean
  order: number
  manageRequest: number
}

export function createWindows() {
  const items = ref<PluginWindowState[]>([])
  const insert = shallowRef<(text: string) => void>()
  const find = (id: number) => items.value.find(w => w.release.id === id)
  let generation = 0
  const touched = new Set<number>()
  const writes = new Map<number, Promise<void>>()
  function persist(id: number, open: boolean) {
    touched.add(id)
    const session = generation
    // Keep fast open/close clicks ordered without blocking other plugins.
    const write = (writes.get(id) ?? Promise.resolve()).then(async () => {
      if (session !== generation) return
      await extensionApi.window(id, open)
    }).catch(() => {
      if (session === generation && writes.get(id) === write)
        ElMessage.warning('浮窗状态未同步，下次登录时可能需要手动调整')
    }).finally(() => {
      if (writes.get(id) === write) writes.delete(id)
    })
    writes.set(id, write)
  }
  async function restore(authenticated: boolean) {
    const session = ++generation
    items.value = []
    touched.clear()
    writes.clear()
    if (!authenticated) return
    try {
      const releases = await extensionApi.windows()
      if (session !== generation) return
      for (const release of releases) {
        if (!touched.has(release.id)) open(release, undefined, false, true)
      }
    } catch {
      if (generation === session) ElMessage.warning('暂时无法恢复插件浮窗，可从插件列表手动打开')
    }
  }
  function close(id: number, save = true) {
    const item = find(id)
    if (!item) return
    focus(item)
    items.value = items.value.filter(w => w.release.id !== id)
    if (save && pluginPages(item.release).length) persist(id, false)
  }
  function focus(item: PluginWindowState) {
    for (const other of items.value) {
      if (other.order > item.order) other.order--
    }
    item.order = items.value.length
  }
  function open(release: Release, context?: NoteContext, manage = false, restoring = false) {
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
      release: markRaw({ ...release }), pages, multiple: !!context?.multiple, collapsed: restoring,
      order: items.value.length + 1, manageRequest: manage ? 1 : 0,
    })
    if (!restoring && pluginPages(release).length) persist(release.id, true)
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
      if (!releases.some(r => r.id === release.id && r.installed && r.enabled)) close(release.id,false)
    }
  }
  return { items, insert, find, open, close, focus, leaveContext, reconcile, restore }
}

const key: InjectionKey<ReturnType<typeof createWindows>> = Symbol('pluginWindows')
export function providePluginWindows() {
  const windows = createWindows()
  provide(key, windows)
  return windows
}
// The Windows client uses the same page components with its own navigation.
export const usePluginWindows = () => inject(key, null)
