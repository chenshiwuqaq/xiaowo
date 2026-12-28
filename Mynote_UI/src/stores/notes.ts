import { useUserStore } from './user'
import { defineStore } from 'pinia'
import { computed, ref, watch } from 'vue'
import { saveWebNote } from '@/repositories/notes'
import { folderApi, noteApi, tagApi, aiApi } from '@/api'
import type { AiStatus, FolderNode, NoteDetail, NoteItem, Tag } from '@/api/types'

/**
 * 笔记工作区状态。
 *
 * 这里是"编辑器页的数据中枢"：目录树、笔记列表、当前笔记、脏标记、自动保存时间
 * 都在一处，视图组件只读状态 + 派发方法，避免三个面板各自请求导致数据打架。
 *
 * 自动保存策略：脏标记 + 由调用方（编辑器）决定何时触发 save，store 不自己起定时器，
 * 这样"用户切换笔记 / 关闭页面前"这些边界都由视图显式处理，不会出现保存与卸载竞态。
 */
export const useNotesStore = defineStore('notes', () => {
  const user = useUserStore()
  const folders = ref<FolderNode[]>([])
  const notes = ref<NoteItem[]>([])
  const trash = ref<NoteItem[]>([])
  const tags = ref<Tag[]>([])
  const current = ref<NoteDetail | null>(null)
  const aiStatus = ref<AiStatus | null>(null)

  const activeFolderId = ref<number>(0)
  const keyword = ref('')
  const filterTagId = ref<number | undefined>(undefined)

  const loadingList = ref(false)
  const loadingDetail = ref(false)
  const saving = ref(false)
  const dirty = ref(false)
  let editVersion = 0
  const lastSavedAt = ref<string>('')
  const saveError = ref<string>('')

  /** 编辑器里选中的文字，AI 面板的润色/扩写以它为准 */
  const selection = ref('')

  const flatFolders = computed(() => {
    const out: { id: number; name: string; depth: number }[] = []
    const walk = (list: FolderNode[], depth: number) => {
      list.forEach((node) => {
        out.push({ id: node.id, name: node.name, depth })
        if (node.children?.length) walk(node.children, depth + 1)
      })
    }
    walk(folders.value, 0)
    return out
  })

  // 类型编号属于各自账户。切换账号时不能复用上个账户的当前笔记。
  watch(() => user.profile?.id, (_, previous) => {
    if (previous == null) return
    closeNote()
    notes.value = []
    trash.value = []
    folders.value = []
    tags.value = []
    activeFolderId.value = 0
    filterTagId.value = undefined
    keyword.value = ''
  })
  const currentType = computed(() => current.value?.noteType ?? user.profile?.noteTypes.defaultId)
  const aiConfigured = computed(() => Boolean(aiStatus.value?.configured))

  async function loadFolders() {
    folders.value = await folderApi.tree()
  }

  async function loadTags() {
    tags.value = await tagApi.list()
  }

  async function loadNotes(options?: { silent?: boolean }) {
    loadingList.value = true
    try {
      notes.value = await noteApi.list({
        folderId: keyword.value.trim() || filterTagId.value ? undefined : activeFolderId.value,
        keyword: keyword.value.trim() || undefined,
        tagId: filterTagId.value,
      })
    } finally {
      loadingList.value = false
      void options
    }
  }

  async function loadTrash() {
    trash.value = await noteApi.trash()
  }

  async function openNote(id: number): Promise<NoteDetail | null> {
    // 切换笔记前若有未保存内容，交给视图决定要不要先保存；这里只做提醒性状态
    loadingDetail.value = true
    try {
      current.value = await noteApi.detail(id)
      dirty.value = false
      saveError.value = ''
      return current.value
    } finally {
      loadingDetail.value = false
    }
  }

  async function createNote(payload: { folderId?: number; noteType?: number; title?: string; content?: string }) {
    const created = await noteApi.create({
      folderId: payload.folderId ?? activeFolderId.value,
      noteType: payload.noteType,
      title: payload.title ?? '',
      content: payload.content ?? '',
    })
    user.applyGrowth(created.growth)
    current.value = created
    dirty.value = false
    await Promise.all([loadNotes(), loadFolders()])
    return created
  }

  /** 保存当前笔记。snapshot 让后端在覆盖前留一份历史版本 */
  async function saveCurrent(payload: { title?: string; content: string; noteType?: number; tagNames?: string[]; snapshot?: boolean }) {
    if (!current.value?.id) return null
    const id = current.value.id
    const version = editVersion
    saving.value = true
    saveError.value = ''
    try {
      const updated = await saveWebNote(current.value, payload, () =>
        current.value?.id === id && editVersion === version)
      user.applyGrowth(updated.growth)
      if (current.value?.id !== id) return updated
      current.value = updated
      dirty.value = version !== editVersion
      lastSavedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
      await loadNotes({ silent: true })
      return updated
    } catch (error) {
      saveError.value = error instanceof Error ? error.message : '保存失败'
      throw error
    } finally {
      saving.value = false
    }
  }

  /** AI 覆盖正文后，用后端返回的详情刷新编辑器 */
  function adoptDetail(detail: NoteDetail) {
    current.value = detail
    dirty.value = false
    lastSavedAt.value = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  }

  async function removeNote(id: number) {
    await noteApi.trashOne(id, current.value?.id === id ? current.value.revision : notes.value.find(n=>n.id===id)?.revision)
    if (current.value?.id === id) current.value = null
    await Promise.all([loadNotes(), loadFolders()])
  }

  async function restoreNote(id: number) {
    await noteApi.restore(id, trash.value.find(n=>n.id===id)?.revision)
    await Promise.all([loadTrash(), loadNotes(), loadFolders()])
  }

  async function permanentRemove(id: number) {
    await noteApi.permanent(id, trash.value.find(n=>n.id===id)?.revision)
    await loadTrash()
  }

  async function refreshAiStatus() {
    try {
      aiStatus.value = await aiApi.status()
    } catch {
      aiStatus.value = null
    }
  }

  function markDirty() {
    editVersion++
    dirty.value = true
  }

  function setSelection(text: string) {
    selection.value = text
  }

  function closeNote() {
    current.value = null
    selection.value = ''
    dirty.value = false
  }

  return {
    folders,
    notes,
    trash,
    tags,
    current,
    aiStatus,
    activeFolderId,
    keyword,
    filterTagId,
    loadingList,
    loadingDetail,
    saving,
    dirty,
    lastSavedAt,
    saveError,
    selection,
    flatFolders,
    currentType,
    aiConfigured,
    loadFolders,
    loadTags,
    loadNotes,
    loadTrash,
    openNote,
    createNote,
    saveCurrent,
    adoptDetail,
    removeNote,
    restoreNote,
    permanentRemove,
    refreshAiStatus,
    markDirty,
    setSelection,
    closeNote,
  }
})
