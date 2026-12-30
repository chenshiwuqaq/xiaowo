import { reviewedText } from './review'
import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { getCurrentWindow } from '@tauri-apps/api/window'
import {
  connect,
  compare,
  type Note,
  type CatalogChange,
  type Brief,
  type Status,
  type DesktopRepository,
  type Imported,
  type Credentials,
} from './repository'
import type { Choice, Dispute, Fields } from '../src/sync/merge'
import { organize, onPage, type Selected, type BatchResult } from './batch'
import { noteLabel, type ReviewItem } from './syncState'
import type Editor from './Editor.vue'
import type { NoteScope } from '../src/api/types'
import { draftText } from '../src/components/notes/noteSources'

export function useWorkspace() {
  const repo = shallowRef<DesktopRepository | null>(null)
  const status = ref<Status>()
  const cloud = computed(() => repo.value?.account === 3)
  const syncing = ref(false)
  const networkError = ref('')
  const historyPreview = ref<{ id: number; title: string; content: string }>()
  const history = ref<{ id: number; title: string; wordCount: number; source: string; createTime: string }[]>(
    [],
  )
  let retry = 0
  let syncingRepo: DesktopRepository | null = null
  const note = ref<Note>()
  const editor = ref<InstanceType<typeof Editor>>()
  const composingMeta = ref(false)
  const inputPending = () => composingMeta.value || editor.value?.composingNow()
  const key = ref(0)
  const list = ref<Brief[]>([])
  const multi = ref(false)
  const selected = ref<Selected[]>([])
  const results = ref<BatchResult[]>([])
  const action = ref<'move' | 'trash'>('move')
  const batchFolder = ref('0')
  const offset = ref(0)
  function clearSelection() {
    selected.value = []
    results.value = []
  }
  function selectPage() {
    selected.value = list.value.slice()
  }
  function selectRow(row: Brief) {
    const rest = selected.value.filter((n) => n.uid !== row.uid)
    selected.value = rest.length === selected.value.length ? [...rest, row] : rest
  }
  function prepareBatch(op: 'move' | 'trash') {
    return act(async () => {
      await search()
      if (!selected.value.length) throw Error('选择已变化，请重新勾选')
      action.value = op
      batchFolder.value = '0'
      panel.value = 'batch'
    })
  }
  function runBatch(retryItem?: BatchResult) {
    return act(async () => {
      const operation = action.value
      let rows = selected.value.slice()
      if (retryItem) {
        const latest = await repo.value!.get(retryItem.id)
        if (latest.uid !== retryItem.uid || latest.remote || latest.fields.deleted)
          throw Error('请先查看笔记并处理冲突')
        if (
          latest.rev !== retryItem.rev &&
          !window.confirm(
            '笔记已变化。确定对「' +
              latest.fields.title +
              '」最新版本执行' +
              (operation === 'trash' ? '回收' : '移动') +
              '吗？',
          )
        )
          return
        rows = [{ id: latest.id, uid: latest.uid, rev: latest.rev, title: latest.fields.title }]
      }
      if (!rows.length) throw Error('请选择当前页的笔记')
      const done = await organize(rows, (item) =>
        call<void>('organize', { ...item, action: operation, folder: batchFolder.value }),
      )
      results.value = retryItem
        ? results.value.map((item) => (item.uid === retryItem.uid ? done[0]! : item))
        : done
      selected.value = []
      panel.value = 'results'
      await update()
      planSync()
    })
  }
  const more = ref(false)
  const term = ref(''),
    scope = ref('all'),
    folder = ref(''),
    tag = ref('')
  const dirty = ref(false),
    busy = ref(false),
    saving = ref(false),
    loaded = ref(false)
  const error = ref(''),
    notice = ref(''),
    panel = ref('')
  const imports = ref<Imported[]>([]),
    destination = ref('0'),
    category = ref(1)
  const conflicts = ref<Dispute[]>([]),
    choices = ref<Choice[]>([]),
    preview = ref<Fields>()
  const backups = ref<{ fields: Fields; time: number }[]>([])
  const tags = ref('')
  const archives = ref<number[]>([])
  let draftTimer = 0
  let draftWrite: Promise<unknown> = Promise.resolve()
  function draftChanged() {
    const n = note.value
    if (!n || !preview.value) return
    n.draft = preview.value.content
    clearTimeout(draftTimer)
    draftTimer = window.setTimeout(() => void saveDraft().catch(report), 200)
  }
  async function saveDraft() {
    clearTimeout(draftTimer)
    const n = note.value
    if (!n?.remote || !preview.value || panel.value !== 'conflict') return
    const api = repo.value!
    const data = {
      id: n.id,
      uid: n.uid,
      rev: n.rev,
      version: n.version,
      choices: [...choices.value],
      draft: n.draft,
    }
    draftWrite = draftWrite.catch(() => undefined).then(() => api.call('resolve', data))
    await draftWrite
  }
  async function closePanel() {
    try {
      await saveDraft()
      panel.value = ''
      if (cloud.value) await update()
    } catch (e) {
      report(e)
    }
  }
  function readBackup(time: number) {
    return act(async () => {
      backups.value = await call('contents', { time })
      panel.value = 'recoveries'
    })
  }
  let change = 0,
    query = 0,
    syncTimer = 0,
    idle = 0,
    maxDelay = 0,
    toast = 0
  let pending: Promise<void> | undefined
  const locked = computed(() => !!note.value?.remote || !!note.value?.fields.deleted || busy.value)
  const kind = ref('')
  const inventory = ref<ReviewItem[]>([])
  const missingImages = ref<string[]>([])
  const state = computed(() => {
    if (saving.value) return '保存中…'
    if (dirty.value) return error.value ? '保存失败 · 请另存草稿' : '尚未保存'
    if (syncing.value) return '正在核对…'
    if (!note.value || !status.value) return '立即同步'
    return noteLabel(note.value.sync, status.value, !!networkError.value)
  })
  function requestUpload(enabled: boolean) {
    return act(async () => {
      if (enabled) {
        inventory.value = await call('inventory')
        panel.value = 'inventory'
      } else {
        await call('upload', { enabled: false })
        await refresh()
      }
    })
  }
  function confirmUpload() {
    return act(async () => {
      await call('upload', { enabled: true, reviewed: inventory.value })
      panel.value = ''
      await refresh()
      message('已允许本账号自动上传')
    }).then(() => {
      if (!error.value && !panel.value) void background()
    })
  }
  async function checkImages() {
    const n = note.value
    const api = repo.value
    if (!n || !api || !cloud.value || !n.fields.content.includes('/upload/image/')) {
      missingImages.value = []
      return
    }
    const rev = n.rev
    const urls = await api.call<string[]>('missingImages', { id: n.id })
    if (api === repo.value && note.value === n && n.rev === rev) missingImages.value = urls
  }
  function loadImages() {
    return act(async () => {
      await call('cache', { id: note.value!.id })
      await checkImages()
      if (missingImages.value.length) message('部分图片未获授权或已缺失，原文引用已保留')
      key.value++
      await refresh()
    })
  }
  function settle() {
    return act(async () => {
      const count = await call<number>('settle')
      message('已确认 ' + count + ' 次核算，其余证据继续保留')
      await refresh()
    })
  }
  function report(e: unknown) {
    error.value = String(e instanceof Error ? e.message : e)
  }
  function message(s: string) {
    notice.value = s
    clearTimeout(toast)
    toast = window.setTimeout(() => (notice.value = ''), 4300)
  }
  const call = <T = void>(op: string, q: unknown = {}) => repo.value!.call<T>(op, q)
  async function refresh() {
    const current = repo.value
    if (!current) return
    const s = await current.status()
    if (repo.value !== current) return
    status.value = s
  }
  async function search() {
    const current = repo.value
    if (!current) return
    const seq = ++query
    const rows = await current.list(
      term.value,
      scope.value,
      folder.value,
      tag.value,
      offset.value,
      scope.value === 'pending' ? kind.value : '',
    )
    if (seq !== query || repo.value !== current) return
    list.value = rows.slice(0, 50)
    selected.value = onPage(list.value, selected.value)
    more.value = rows.length > 50
  }
  let searchTimer = 0
  watch([term, scope, folder, tag, kind], () => {
    query++
    clearSelection()
    list.value = []
    offset.value = 0
    clearTimeout(searchTimer)
    searchTimer = window.setTimeout(() => void search().catch(report), 120)
  })
  let assisted = false
  function accepted() {
    assisted = true
    edit()
    void flush().catch(report)
  }
  function useNote(next?: Note) {
    assisted = false
    note.value = next
    missingImages.value = []
    void checkImages().catch(report)
    tags.value = next?.fields.tagNames.join('，') ?? ''
    dirty.value = false
    key.value++
    change++
  }
  function planSync() {
    clearTimeout(syncTimer)
    if (status.value?.online && (!cloud.value || status.value.writable))
      syncTimer = window.setTimeout(() => void sync(), 3000)
  }
  function edit() {
    if (!note.value || note.value.remote || note.value.fields.deleted) return
    dirty.value = true
    change++
    clearTimeout(syncTimer)
    clearTimeout(idle)
    idle = window.setTimeout(() => {
      if (!inputPending()) void flush().catch(report)
    }, 300)
    if (!maxDelay) maxDelay = window.setTimeout(() => void flush().catch(report), 2000)
  }
  function snapshot(n: Note) {
    return {
      ...n.fields,
      content: editor.value?.read() ?? n.fields.content,
      tagNames: [
        ...new Set(
          tags.value
            .split(/[,，]/)
            .map((x) => x.trim())
            .filter(Boolean),
        ),
      ],
    }
  }
  async function flush() {
    clearTimeout(idle)
    clearTimeout(maxDelay)
    maxDelay = 0
    while (pending) await pending
    if (composingMeta.value) throw Error('请完成输入法选词后再保存')
    const n = note.value
    if (!n || n.remote || n.fields.deleted) return
    const fields = snapshot(n)
    if (!dirty.value && JSON.stringify(fields) === JSON.stringify(n.fields)) return
    const version = change
    saving.value = true
    dirty.value = true
    const write = async () => {
      const updated = await repo.value!.save({ ...n, fields }, assisted ? 'ai' : undefined)
      assisted = false
      if (n !== note.value) return
      n.uid = updated.uid
      n.rev = updated.rev
      n.sync = updated.sync
      n.fields.content = fields.content
      n.fields.tagNames = fields.tagNames
      editor.value?.acknowledge(fields.content)
      n.fields.content = updated.fields.content
      void checkImages().catch(report)
      dirty.value = version !== change
      if (updated.remote && !dirty.value && !inputPending()) useNote(updated)
      else {
        n.cloud = updated.cloud
        n.base = updated.base
        n.serverId = updated.serverId
      }
      error.value = ''
      planSync()
      await Promise.all([refresh(), search()])
    }
    pending = write().finally(() => {
      pending = undefined
      saving.value = false
    })
    await pending
  }
  async function act(action: () => Promise<void>, save = true) {
    if (busy.value) return
    let acquired = false
    error.value = ''
    try {
      if (save) await flush()
      if (busy.value) return
      busy.value = true
      acquired = true
      if (save && dirty.value) await flush()
      await action()
    } catch (e) {
      report(e)
    } finally {
      if (acquired) busy.value = false
    }
  }
  async function update() {
    await Promise.all([refresh(), search()])
    const n = note.value
    if (n && !dirty.value && !saving.value && !inputPending()) {
      const revision = change
      const next = await repo.value!.get(n.id)
      if (n !== note.value || revision !== change || dirty.value || inputPending()) return
      if (n.uid !== next.uid && (!n.serverId || n.serverId !== next.serverId)) {
        useNote()
        message('原件已删除，请在设置中查看可恢复的原稿')
        return
      }
      if (n.rev !== next.rev || !!n.remote !== !!next.remote) useNote(next)
      else
        Object.assign(n, {
          uid: next.uid,
          sync: next.sync,
          base: next.base,
          cloud: next.cloud,
          serverId: next.serverId,
          remote: next.remote,
          version: next.version,
          choices: next.choices,
          draft: next.draft,
        })
    }
  }
  async function transfer() {
    await repo.value!.sync()
    if (status.value?.prefs.download && status.value.protocol !== 0) await call('cache')
    await update()
  }
  async function background(full = false, target?: number) {
    const api = repo.value
    if (!api || !status.value?.online || status.value.expired || syncingRepo === api) return
    syncingRepo = api
    syncing.value = true
    networkError.value = ''
    const poll = window.setInterval(() => {
      if (api === repo.value && !busy.value) void Promise.all([refresh(), search()]).catch(report)
    }, 1000)
    try {
      await api.sync(
        full,
        (id) =>
          api === repo.value &&
          (!note.value ||
            note.value.id !== id ||
            (!dirty.value && !saving.value && !panel.value && !inputPending())),
        target,
      )
      if (api !== repo.value) return
      await refresh()
      if (!status.value.catalog?.types?.items.some((t) => t.id === category.value))
        category.value = status.value.catalog?.types?.defaultId ?? 1
      if (status.value.prefs.download && status.value.protocol === 1) {
        await api.call('cache')
        if (api === repo.value) await checkImages()
      }
      retry = 0
    } catch (e) {
      if (api !== repo.value || !status.value?.online) return
      networkError.value = String(e)
      await refresh()
      if (!status.value?.expired && retry < 4) {
        const delay = [2, 5, 15, 60][retry++]!
        clearTimeout(syncTimer)
        syncTimer = window.setTimeout(() => void sync(), delay * 1000 + Math.random() * 750)
      }
    } finally {
      clearInterval(poll)
      if (syncingRepo === api) {
        syncingRepo = null
        syncing.value = false
      }
      if (api === repo.value) {
        try {
          if (!panel.value && !busy.value) await update()
          else await Promise.all([refresh(), search()])
          if (!note.value && !busy.value && !panel.value && list.value[0]) {
            const n = await api.get(list.value[0].id)
            if (api === repo.value && !note.value && !busy.value) useNote(n)
          }
        } catch (e) {
          report(e)
        }
      }
    }
  }
  async function sync(full = false, target?: number) {
    if (!repo.value || !status.value?.online || panel.value || busy.value) return
    if (cloud.value) {
      if (status.value.expired) {
        if (full) panel.value = 'reauth'
        return
      }
      try {
        await flush()
        await background(full, target)
      } catch (e) {
        report(e)
      }
      return
    }
    if (
      !status.value.pending &&
      !status.value.inbox &&
      status.value.last &&
      !dirty.value &&
      document.activeElement?.closest('.editor')
    )
      return
    await act(transfer)
  }
  async function login(account?: number, credentials?: Credentials) {
    await act(async () => {
      repo.value = await connect(account, credentials)
      if (!repo.value) return
      await refresh()
      await search()
      category.value = status.value?.catalog?.types?.defaultId ?? 1
      if (!cloud.value && status.value?.online) await transfer()
      if (list.value[0]) useNote(await repo.value.get(list.value[0].id))
    }, false)
    loaded.value = true
    if (cloud.value) void background()
  }
  function verify(credentials: Credentials) {
    return act(async () => {
      await call('reauth', credentials)
      panel.value = ''
      retry = 0
      await refresh()
    }).then(() => {
      if (!error.value) void background()
    })
  }
  function catalogEdit(change: CatalogChange) {
    return act(async () => {
      await call('catalogEdit', change)
      panel.value = ''
      resetFilters()
      message('云端已保存，正在更新本机清单')
    }).then(() => {
      if (!panel.value && !error.value) void background(true)
    })
  }
  function historyAction(op: 'historyPreview' | 'restoreHistory' | 'erase', historyId?: number) {
    return act(async () => {
      const n = note.value!
      const request = { id: n.id, uid: n.uid, cloud: n.cloud, rev: n.rev, historyId }
      if (op === 'historyPreview') {
        const result = await call<{ title: string; content: string }>(op, request)
        historyPreview.value = { ...result, id: historyId! }
        return
      }
      if (
        !window.confirm(
          op === 'erase'
            ? '永久删除这篇云端笔记及历史？此操作无法撤销。'
            : '将云端标题和正文恢复到所选版本？恢复前会备份当前稿。',
        )
      )
        return
      await call(op, request)
      if (op === 'erase') useNote()
      historyPreview.value = undefined
      history.value = []
      panel.value = ''
      await update()
      message(op === 'erase' ? '已永久删除' : '已恢复历史版本')
    })
  }
  function equip(rank: number) {
    return act(async () => {
      await call('equip', { rank })
      await refresh()
      message('已更新佩戴头衔')
    })
  }
  function onlineAction(op: 'copy' | 'history' | 'checkin') {
    return act(async () => {
      if (!status.value?.online || status.value.expired) throw Error('请先恢复连接并验证账号')
      if (syncing.value) throw Error('下载完成后再试')
      const n = note.value
      const q = { id: n?.id, rev: n?.rev }
      try {
        if (op === 'history') {
          historyPreview.value = undefined
          history.value = await call('history', q)
          panel.value = 'history'
        } else if (op === 'checkin') {
          const before = status.value.xp
          const growth = await call<{ xp: number; streak: number }>('checkin')
          message(
            '已签到 · 连续 ' + growth.streak + ' 天 · 本次增加 ' + Math.max(0, growth.xp - before) + ' XP',
          )
        } else {
          await call('copy', q)
          panel.value = ''
          message('云端副本已创建，原稿仍单独保留')
        }
      } finally {
        await refresh()
      }
    }).then(() => {
      if (op === 'copy' && !error.value) void background()
    })
  }
  function toggle() {
    return act(async () => {
      const online = !status.value?.online
      await call('online', { online })
      await refresh()
      networkError.value = ''
      retry = 0
      if (online && !cloud.value) await transfer()
    }).then(() => {
      if (cloud.value && status.value?.online) void background()
    })
  }
  function logout(first = false) {
    return act(async () => {
      if (first) {
        if (!status.value?.online) throw Error('请先恢复连接')
        await transfer()
        if (status.value?.pending) throw Error('仍有笔记待处理')
      }
      await call('logout')
      clearTimeout(syncTimer)
      repo.value = null
      syncingRepo = null
      syncing.value = false
      retry = 0
      networkError.value = ''
      historyPreview.value = undefined
      history.value = []
      clearSelection()
      multi.value = false
      batchFolder.value = '0'
      kind.value = ''
      inventory.value = []
      missingImages.value = []
      destination.value = '0'
      category.value = 1
      status.value = undefined
      list.value = []
      useNote()
      term.value = tag.value = folder.value = panel.value = notice.value = ''
      scope.value = 'all'
      offset.value = 0
      imports.value = []
      backups.value = []
      conflicts.value = []
      archives.value = []
      choices.value = []
      preview.value = undefined
      document.documentElement.dataset.theme = 'light'
    })
  }
  function homeNote(item: { id: number; uid: string }) {
    return act(async () => {
      const next = await repo.value!.get(item.id)
      if (next.uid !== item.uid) throw Error('笔记已变更，请重新打开首页')
      panel.value = ''
      useNote(next)
    })
  }
  function open(id: number) {
    return act(async () => {
      useNote(await repo.value!.get(id))
    })
  }
  function blank(title = '', content = ''): Fields {
    return {
      title,
      content,
      folderId: destination.value,
      noteType: category.value,
      tagNames: [],
      top: false,
      deleted: false,
    }
  }
  function resetFilters() {
    term.value = tag.value = folder.value = ''
    scope.value = 'all'
    offset.value = 0
  }
  function create() {
    return act(async () => {
      destination.value = folder.value || '0'
      resetFilters()
      useNote(await repo.value!.create(blank()))
      await update()
      planSync()
    })
  }
  function trash() {
    return act(async () => {
      const n = note.value!
      await repo.value!.save({ ...n, fields: { ...n.fields, deleted: !n.fields.deleted } })
      useNote()
      await update()
      planSync()
      if (list.value[0]) useNote(await repo.value!.get(list.value[0].id))
    })
  }
  function pick() {
    return act(async () => {
      imports.value = await call<Imported[]>('pick')
      destination.value = folder.value || '0'
      if (imports.value.length) panel.value = 'import'
    })
  }
  function importDocs() {
    return act(async () => {
      let latest: Note | undefined
      for (const file of imports.value) {
        if (file.done || (!file.content && file.content !== '')) continue
        try {
          latest = await repo.value!.create(blank(file.title, file.content), true)
          file.done = true
          file.error = ''
        } catch (e) {
          file.error = String(e)
        }
      }
      if (latest) {
        resetFilters()
        useNote(latest)
        await update()
        planSync()
      }
      if (imports.value.every((i) => i.done)) {
        panel.value = ''
        message('已导入 ' + imports.value.length + ' 篇笔记')
      }
    })
  }
  function exportDocs(mode: string) {
    return act(async () => {
      const n = note.value
      const result = await call<number | null>('export', {
        selected:
          mode === 'selected' ? selected.value.map(({ id, uid, rev }) => ({ id, uid, rev })) : undefined,
        draft: mode === 'draft' && n ? snapshot(n) : undefined,
        id: ['md', 'txt', 'images'].includes(mode) ? n?.id : undefined,
        txt: mode === 'txt',
        images: ['images', 'pending', 'all', 'draft', 'selected'].includes(mode),
        pending: mode === 'pending',
      })
      if (result !== null) {
        panel.value = ''
        message(result ? '已导出，缺少 ' + result + ' 个资源，见 assets/missing.txt' : '已导出到所选位置')
      }
    }, mode !== 'draft')
  }
  function review() {
    return act(async () => {
      const n = note.value!
      choices.value = n.choices ?? []
      const result = await compare(n, choices.value)
      conflicts.value = result.conflicts
      preview.value = result.fields
      if (n.draft != null) preview.value.content = n.draft
      panel.value = 'conflict'
    })
  }
  function choose(i: number, side: Choice) {
    return act(async () => {
      const n = note.value!
      if (n.draft != null && !window.confirm('重新选择会替换手动编辑的预览。继续吗？')) return
      choices.value[i] = side
      preview.value = (await compare(n, choices.value)).fields
      n.draft = null
      await saveDraft()
      n.choices = choices.value
    })
  }
  function resolve() {
    return act(async () => {
      await saveDraft()
      const next = await repo.value!.resolve(note.value!, preview.value!)
      panel.value = ''
      useNote(next)
      await update()
      planSync()
    })
  }
  const noteScope: NoteScope = {
    async search(keyword, offset) {
      const rows = await repo.value!.list(keyword, 'all', '', '', offset)
      return rows.map(n => ({ id: n.id, uid: n.uid, revision: String(n.rev), title: n.title, summary: n.summary }))
    },
    async prepare(choices, rewrite = false) {
      const api = repo.value!
      if (choices.some(item => item.uid === note.value?.uid)) {
        await flush()
        if (dirty.value || inputPending()) throw Error('请先保存本机稿')
      }
      const prepared = []
      for (const item of choices) {
        const n = await api.get(item.id)
        if (api !== repo.value || n.uid !== item.uid || n.fields.deleted || n.remote)
          throw Error('笔记不可用或有冲突，请重新选择')
        const content = draftText(n.fields.content, rewrite, choices.length)
        prepared.push({ ...item, revision: String(n.rev), title: n.fields.title, content })
      }
      return prepared
    },
    async apply(item, preview) {
      if (busy.value || syncing.value || inputPending()) throw Error('正在编辑或同步，请稍后重试')
      const api = repo.value!
      busy.value = true
      try {
        const n = await api.get(item.id)
        if (api !== repo.value || n.uid !== item.uid || String(n.rev) !== item.revision || n.remote ||
            n.fields.deleted || n.fields.content !== preview.original ||
            (note.value?.uid === n.uid && (dirty.value || saving.value || snapshot(note.value).content !== preview.original)))
          throw Error('本机稿已变化，请重新润色')
        const saved = await api.call<Note>('save', {
          id: n.id, uid: n.uid, rev: n.rev, source: 'ai', fields: { ...n.fields, content: preview.revised },
        })
        if (api === repo.value) {
          if (note.value?.uid === saved.uid && !dirty.value) useNote(saved)
          planSync()
          void Promise.all([refresh(), search()]).catch(report)
        }
        return String(saved.rev)
      } finally {
        busy.value = false
      }
    },
  }

  async function applyResult(anchor: import('./review').Anchor, proposal: import('./review').Proposal) {
    await act(async () => {
      const n = note.value
      if (!n || dirty.value || inputPending() || n.remote || n.fields.deleted)
        throw Error('当前稿不可写，请先复制结果')
      const content = reviewedText(anchor, { uid: n.uid, rev: n.rev, content: snapshot(n).content }, proposal)
      // A result must never fall back to the ordinary race/merge path.
      const next = await call<Note>('save', {
        id: n.id,
        uid: n.uid,
        rev: n.rev,
        source: 'ai',
        fields: { ...n.fields, content },
      })
      useNote(next)
      panel.value = ''
      planSync()
      await update()
    })
  }
  function preference() {
    return act(async () => {
      await call('prefs', status.value!.prefs)
      if (status.value!.prefs.download && status.value!.online && status.value!.protocol !== 0)
        await call('cache')
      await refresh()
    })
  }
  function utility(op: string) {
    return act(async () => {
      if (op === 'backups') {
        archives.value = await call('backups')
        panel.value = 'backups'
        return
      }
      if (op === 'diagnostics') {
        if (await call<boolean>('diagnostics')) message('已导出脱敏诊断信息')
        return
      }
      if (op === 'recoveries') {
        backups.value = await call(op)
        panel.value = op
        return
      }
      await call(op, { clear: true })
      if (op === 'cache') await checkImages()
      await refresh()
      message('操作完成')
    })
  }
  function restoreCopy(fields: Fields) {
    return act(async () => {
      const source = fields === note.value?.fields ? snapshot(note.value!) : fields
      useNote(
        await repo.value!.create(
          { ...source, deleted: false, title: ('恢复 · ' + fields.title).slice(0, 200) },
          true,
        ),
      )
      resetFilters()
      panel.value = ''
      await update()
      planSync()
    })
  }
  function page(step: number) {
    clearSelection()
    list.value = []
    offset.value += step * 50
    void search().catch(report)
  }
  async function withSavedWorkspace(install: () => Promise<void>) {
    if (busy.value || syncing.value || !loaded.value) throw Error('本机操作或同步尚未结束，请稍后重试')
    if (inputPending()) throw Error('请先完成输入法选词或等待图片保存')
    busy.value = true
    try {
      await saveDraft()
      await flush()
      if (dirty.value) await flush()
      if (dirty.value || inputPending() || syncing.value) throw Error('文稿尚未保存完毕，请稍后重试')
      await install()
    } finally {
      busy.value = false
    }
  }
  onMounted(async () => {
    await getCurrentWindow().onCloseRequested(async (event) => {
      if (inputPending()) {
        event.preventDefault()
        message('请先完成输入法选词或等待图片保存')
        return
      }
      if (busy.value) {
        event.preventDefault()
        message('正在完成本机操作，请稍后关闭')
        return
      }
      try {
        await saveDraft()
        await flush()
        if (dirty.value) await flush()
        if (dirty.value) event.preventDefault()
      } catch (e) {
        event.preventDefault()
        report(e)
      }
    })
    window.addEventListener(
      'keydown',
      (e) => {
        if (e.ctrlKey && e.key.toLowerCase() === 's') {
          e.preventDefault()
          if (!e.isComposing) void flush().catch(report)
        }
        if (e.key === 'F5' || (e.ctrlKey && e.key.toLowerCase() === 'r')) e.preventDefault()
      },
      true,
    )
    window.addEventListener('blur', () => {
      if (!busy.value && !inputPending()) void flush().catch(report)
    })
    window.addEventListener('focus', () => {
      if (!dirty.value) void sync()
    })
    window.addEventListener('online', () => {
      retry = 0
      void sync()
    })
    setInterval(() => {
      if (!dirty.value) void sync()
    }, 60000)
    await login()
  })
  return {
    withSavedWorkspace,
    homeNote,
    noteScope,
    equip,
    historyAction,
    historyPreview,
    catalogEdit,
    multi,
    selected,
    results,
    action,
    batchFolder,
    selectRow,
    selectPage,
    clearSelection,
    prepareBatch,
    runBatch,
    composingMeta,
    kind,
    inventory,
    requestUpload,
    confirmUpload,
    missingImages,
    loadImages,
    settle,
    closePanel,
    cloud,
    syncing,
    networkError,
    history,
    verify,
    onlineAction,
    archives,
    accepted,
    applyResult,
    draftChanged,
    readBackup,
    repo,
    status,
    note,
    editor,
    key,
    list,
    offset,
    more,
    term,
    scope,
    folder,
    tag,
    dirty,
    busy,
    loaded,
    error,
    notice,
    panel,
    imports,
    destination,
    category,
    conflicts,
    choices,
    preview,
    backups,
    tags,
    locked,
    state,
    edit,
    flush,
    report,
    login,
    logout,
    sync,
    toggle,
    open,
    create,
    trash,
    pick,
    importDocs,
    exportDocs,
    review,
    choose,
    resolve,
    preference,
    utility,
    restoreCopy,
    page,
  }
}
