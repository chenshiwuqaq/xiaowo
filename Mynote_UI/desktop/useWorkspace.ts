import { computed, onMounted, ref, shallowRef, watch } from 'vue'
import { getCurrentWindow } from '@tauri-apps/api/window'
import {
  connect,
  compare,
  type Note,
  type Brief,
  type Status,
  type DesktopRepository,
  type Imported,
  type Credentials,
} from './repository'
import type { Choice, Dispute, Fields } from '../src/sync/merge'
import type Editor from './Editor.vue'

export function useWorkspace() {
  const repo = shallowRef<DesktopRepository | null>(null)
  const status = ref<Status>()
  const cloud = computed(() => repo.value?.account === 3)
  const syncing = ref(false)
  const networkError = ref('')
  const history = ref<{ title: string; wordCount: number; source: string; createTime: string }[]>([])
  let retry = 0
  let syncingRepo: DesktopRepository | null = null
  const note = ref<Note>()
  const editor = ref<InstanceType<typeof Editor>>()
  const key = ref(0)
  const list = ref<Brief[]>([])
  const offset = ref(0)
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
  const remote = ref({ content: '', version: 0 })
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
    const data = { id: n.id, rev: n.rev, version: n.version, choices: [...choices.value], draft: n.draft }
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
  const state = computed(() =>
    syncing.value && !dirty.value
      ? '同步中…'
      : status.value?.expired && !dirty.value
        ? '请重新验证'
        : networkError.value && !dirty.value
          ? '重试连接'
          : error.value
            ? '操作失败'
            : saving.value
              ? '保存中…'
              : dirty.value
                ? '尚未保存'
                : status.value?.conflicts
                  ? '有冲突待处理'
                  : status.value?.pending
                    ? '已存本机 · ' + status.value.pending + ' 篇待同步'
                    : status.value?.online && !status.value.inbox && status.value.last
                      ? cloud.value
                        ? status.value.writable
                          ? '已同步'
                          : '已下载'
                        : '已同步至模拟端'
                      : '已存本机',
  )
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
    document.documentElement.dataset.theme = s.prefs.dark ? 'dark' : 'light'
  }
  async function search() {
    const current = repo.value
    if (!current) return
    const seq = ++query
    const rows = await current.list(term.value, scope.value, folder.value, tag.value, offset.value)
    if (seq !== query || repo.value !== current) return
    list.value = rows.slice(0, 50)
    more.value = rows.length > 50
  }
  let searchTimer = 0
  watch([term, scope, folder, tag], () => {
    query++
    offset.value = 0
    clearTimeout(searchTimer)
    searchTimer = window.setTimeout(() => void search().catch(report), 120)
  })
  function useNote(next?: Note) {
    note.value = next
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
    idle = window.setTimeout(() => void flush().catch(report), 300)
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
    const n = note.value
    if (!n || n.remote || n.fields.deleted) return
    const fields = snapshot(n)
    if (!dirty.value && JSON.stringify(fields) === JSON.stringify(n.fields)) return
    const version = change
    saving.value = true
    dirty.value = true
    const write = async () => {
      const updated = await repo.value!.save({ ...n, fields })
      if (n !== note.value) return
      n.rev = updated.rev
      n.fields.content = fields.content
      n.fields.tagNames = fields.tagNames
      editor.value?.acknowledge(fields.content)
      dirty.value = version !== change
      if (updated.remote && !dirty.value && !editor.value?.composingNow()) useNote(updated)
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
    if (n && !dirty.value && !saving.value && !editor.value?.composingNow()) {
      const revision = change
      const next = await repo.value!.get(n.id)
      if (n !== note.value || revision !== change || dirty.value || editor.value?.composingNow()) return
      if (n.uid !== next.uid || n.rev !== next.rev || !!n.remote !== !!next.remote) useNote(next)
      else
        Object.assign(n, {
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
  async function background(full = false) {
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
            (!dirty.value && !saving.value && !panel.value && !editor.value?.composingNow())),
      )
      if (api !== repo.value) return
      await refresh()
      if (!status.value.catalog?.types?.items.some((t) => t.id === category.value))
        category.value = status.value.catalog?.types?.defaultId ?? 1
      if (status.value.prefs.download && status.value.protocol === 1) await api.call('cache')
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
  async function sync(full = false) {
    if (!repo.value || !status.value?.online || panel.value || busy.value) return
    if (cloud.value) {
      if (status.value.expired) {
        if (full) panel.value = 'reauth'
        return
      }
      try {
        await flush()
        await background(full)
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
  function onlineAction(op: 'copy' | 'history' | 'checkin') {
    return act(async () => {
      if (!status.value?.online || status.value.expired) throw Error('请先恢复连接并验证账号')
      if (syncing.value) throw Error('下载完成后再试')
      const n = note.value
      const q = { id: n?.id, rev: n?.rev }
      try {
        if (op === 'history') {
          history.value = await call('history', q)
          panel.value = 'history'
        } else if (op === 'checkin') {
          await call('checkin')
          message('签到成功')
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
      history.value = []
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
      remote.value = { version: 0, content: '' }
      document.documentElement.dataset.theme = 'light'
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
        draft: mode === 'draft' && n ? snapshot(n) : undefined,
        id: ['md', 'txt', 'images'].includes(mode) ? n?.id : undefined,
        txt: mode === 'txt',
        images: ['images', 'pending', 'all', 'draft'].includes(mode),
        pending: mode === 'pending',
      })
      if (result !== null) {
        panel.value = ''
        message(result ? '已导出，缺少 ' + result + ' 个资源，见 assets/missing.txt' : '已导出到所选位置')
      }
    }, mode !== 'draft')
  }
  function simulate() {
    return act(async () => {
      remote.value = await call('simulate', { id: note.value!.id })
      panel.value = 'remote'
    })
  }
  function submitRemote() {
    return act(async () => {
      await call('simulate', { ...remote.value, id: note.value!.id })
      panel.value = ''
      if (status.value?.online) await transfer()
      else message('模拟网页已保存，恢复连接时将比较版本')
    })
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
      await refresh()
      message('操作完成')
    })
  }
  function restoreCopy(fields: Fields) {
    return act(async () => {
      useNote(
        await repo.value!.create(
          { ...fields, deleted: false, title: ('恢复 · ' + fields.title).slice(0, 200) },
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
    offset.value += step * 50
    void search().catch(report)
  }
  onMounted(async () => {
    await getCurrentWindow().onCloseRequested(async (event) => {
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
      if (!busy.value) void flush().catch(report)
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
    closePanel,
    cloud,
    syncing,
    networkError,
    history,
    verify,
    onlineAction,
    archives,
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
    remote,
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
    simulate,
    submitRemote,
    review,
    choose,
    resolve,
    preference,
    utility,
    restoreCopy,
    page,
  }
}
