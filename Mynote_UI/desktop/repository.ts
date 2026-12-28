import { invoke } from '@tauri-apps/api/core'
import type { Fields, Choice, Dispute } from '../src/sync/merge'

import type { SyncInfo } from './syncState'

export type Note = {
  sync: SyncInfo
  id: number
  rev: number
  uid: string
  fields: Fields
  cloud: number
  serverId: number | null
  draft: string | null
  base: Fields | null
  remote: Fields | null
  choices: Choice[] | null
  version: number | null
}
export type Brief = Pick<Note, 'id' | 'rev' | 'uid' | 'sync'> & {
  title: string
  summary: string
  modified: number
  top: boolean
  pending: boolean
  conflict: boolean
}
export type Preferences = {
  brand?: string
  background?: string
  dark?: boolean
  size?: number
  font?: string
  download?: boolean
  upload?: boolean
}
export type Folder = {
  id: number
  name: string
  children: Folder[]
  icon?: string
  sortOrder?: number
  parentId?: number
}
export type Category = { id: number; name: string; mode: string; plugins: string[]; allExtensions?: boolean }
export type CatalogChange = { entity: string; action: string; id?: number; data: Record<string, unknown> }
export type Credentials = { username: string; password: string }
export type Status = {
  growth?: import('../src/api/types').Growth
  name?: string
  protocol?: number
  canPush?: boolean
  writable?: boolean
  complete?: boolean
  expired?: boolean
  checkedIn?: boolean
  level?: number
  catalog?: {
    missing?: number
    folders?: Folder[]
    types?: { defaultId: number; items: Category[] }
    tags?: { id: number; name: string; color: string }[]
  }
  pending: number
  downloaded: number
  total: number
  conflicts: number
  online: boolean
  last: number
  prefs: Preferences
  bytes: number
  xp: number
  inbox: number
  events: number
  held: number
}
export type Imported = { name: string; title: string; content: string; error?: string; done?: boolean }

export function openRegistration() {
  return invoke('workspace', { op: 'web', session: '', q: { page: 'login' } })
}
export async function connect(account?: number, credentials?: Credentials) {
  const auth = await invoke<{ session: string; account: number } | null>('workspace', {
    op: account ? 'login' : 'resume',
    q: { account, ...credentials },
    session: '',
  })
  return auth ? new DesktopRepository(auth.session, auth.account) : null
}
export class DesktopRepository {
  readonly session: string
  readonly account: number
  constructor(session: string, account: number) {
    this.session = session
    this.account = account
  }
  call<T = void>(op: string, q: unknown = {}) {
    return invoke<T>('workspace', { session: this.session, op, q })
  }
  status() {
    return this.call<Status>('status')
  }
  list(term: string, scope: string, folder: string, tag: string, offset: number, kind = '') {
    return this.call<Brief[]>('list', { term, scope, folder, tag, offset, kind })
  }
  get(id: number) {
    return this.call<Note>('get', { id })
  }
  create(fields: Fields, imported = false) {
    return this.call<Note>('save', { fields, import: imported })
  }
  async save({ id, uid, rev, fields, base, cloud, remote }: Note, source?: 'ai') {
    try {
      return await this.call<Note>('save', { id, uid, rev, fields, source })
    } catch (e) {
      if (remote || !['版本已更新，请先另存当前稿', '请先处理冲突'].includes(String(e))) throw e
      return this.call<Note>('save', { id, uid, rev, fields, source, base, cloud, race: true })
    }
  }
  resolve(n: Note, fields: Fields) {
    return this.call<Note>('resolve', { id: n.id, uid: n.uid, rev: n.rev, version: n.version, fields })
  }
  async sync(full = false, canResolve: (id: number) => boolean = () => true, target?: number) {
    const ids = await this.call<number[]>('sync', { full, target })
    let changed = false
    for (const id of ids) {
      if (target && id !== target) continue
      const n = await this.get(id)
      if (!n.remote || !n.base || n.choices?.length || n.draft != null || !canResolve(id)) continue
      const result = await compare(n)
      if (result.conflicts.length || !canResolve(id)) continue
      await this.resolve(n, result.fields)
      changed = true
    }
    if (changed) await this.call('sync', { target })
  }
}

export function compare(n: Note, choices: Choice[] = []) {
  return new Promise<{ fields: Fields; conflicts: Dispute[] }>((resolve, reject) => {
    const worker = new Worker(new URL('./merge.worker.ts', import.meta.url), { type: 'module' })
    const stop = () => {
      worker.terminate()
      clearTimeout(timer)
    }
    const timer = setTimeout(() => {
      stop()
      reject(Error('文档过大，已保留三份原文，请稍后重试'))
    }, 3000)
    worker.onmessage = ({ data }) => {
      stop()
      resolve(data)
    }
    worker.onerror = () => {
      stop()
      reject(Error('合并失败，原件已保留'))
    }
    worker.postMessage(
      JSON.parse(JSON.stringify({ base: n.base, local: n.fields, remote: n.remote, choices })),
    )
  })
}
