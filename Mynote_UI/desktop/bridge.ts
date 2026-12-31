import { Channel, invoke } from '@tauri-apps/api/core'
import { shallowRef, reactive } from 'vue'
import type { DesktopRepository } from './repository'
import type { UserProfile, Growth } from '../src/api/types'
import { aiPreferences } from '../src/utils/aiPreferences'

let owner: DesktopRepository | null = null
let automatic = false
export function bindAccount(repo: DesktopRepository | null) {
  outgoing.value?.decide(false)
  owner = repo
  snapshot = undefined
  automatic = false
  account.profile = null
  account.growth = null
  account.growthError = ''
  account.media = {}
}
function current() {
  if (owner?.account !== 3) throw Error('请先登录云端账号')
  return owner
}
function check(repo: DesktopRepository, signal?: AbortSignal) {
  if (repo !== owner || signal?.aborted || !navigator.onLine)
    throw new DOMException('连接已变化，操作已取消', 'AbortError')
}
export function getCode(e: unknown) {
  return Number(/（(\d+)）/.exec(String(e))?.[1] || 0)
}
type Options = { params?: unknown; signal?: AbortSignal }
export const outgoing = shallowRef<{ text: string; decide: (send: boolean) => void }>()
async function confirmSend(url: string, payload: unknown, signal?: AbortSignal) {
  const sources = ['/ai/tools/run', '/ai/tools/agent'].includes(url)
    ? (payload as { sources?: { title: string; content: string }[] } | undefined)?.sources
    : undefined
  const scopeList = sources?.map((n, i) => '[' + (i + 1) + '] ' + n.title + ' · ' + n.content.length + ' 字符')
  const details =
    JSON.stringify(
      sources ? { ...payload as object, sources: scopeList } : payload,
      (key, value) =>
        /api.?key|secret|password|token|authorization|ticket|confirmation/i.test(key) ? '已隐藏' : value,
      2,
    ) || ''
  const scope = sources ? '将发送勾选的 ' + sources.length + ' 篇本机稿标题和正文（含未同步修改，长文按篇摘录）。'
    : (payload as { noteId?: number } | undefined)?.noteId ? '服务可读取当前笔记的云端正文。' : ''
  const text = scope + '模型或外部服务可能计费。'
  if (
    url.startsWith('/ai/') &&
    document.querySelector('.writer') &&
    url !== '/ai/config/test' &&
    !url.startsWith('/ai/diagram')
  ) {
    if (outgoing.value) throw Error('请先处理上一个请求')
    const data = payload as { question?: string; action?: string; selection?: string; instruction?: string }
    const content =
      url === '/ai/chat/stream'
        ? data.question
        : url === '/ai/rewrite' || url === '/ai/action'
          ? data.instruction || data.selection || '将使用云端正文'
          : details
    await new Promise<void>((resolve, reject) => {
      function cancel() {
        decide(false)
      }
      function decide(send: boolean) {
        signal?.removeEventListener('abort', cancel)
        outgoing.value = undefined
        if (send) resolve()
        else reject(Error('已取消请求'))
      }
      signal?.addEventListener('abort', cancel, { once: true })
      outgoing.value = { text: text + '\n\n' + (content || ''), decide }
    })
    return
  }
  if (
    !window.confirm(
      '确认发出在线请求？\n' +
        text +
        '\n' +
        details.slice(0, 1600) +
        (details.length > 1600 ? '\n… 共 ' + details.length + ' 字符' : ''),
    )
  )
    throw Error('已取消请求')
}
async function request<T>(method: string, url: string, data?: unknown, extra: Options = {}): Promise<T> {
  if (
    !owner &&
    ((url === '/auth/check-account' && method === 'GET') ||
      (['/auth/recovery/question', '/auth/recovery/reset'].includes(url) && method === 'POST'))
  ) {
    return invoke<T>('workspace', { op: url.slice(6), session: '', q: data || extra.params }).catch((error) => {
      throw Error(String(error))
    })
  }
  const repo = current()
  check(repo, extra.signal)
  if (url === '/ai/completion' && !automatic) throw Error('本机未启用自动联想')
  if (
    /^\/ai\/(suggest|action|rewrite|references|knowledge|diagram|config\/test|tools\/(agent(\/resume)?|run|trial))$/.test(
      url,
    ) ||
    (method !== 'GET' && !/^\/extensions\/\d+\/platform\/(connection|call|parse|save|pick)$/.test(url) && (/^\/(market|extensions)(\/|$)/.test(url) || url === '/ai/tools/mine'))
  ) {
    await confirmSend(url, data instanceof FormData ? '上传所选插件包' : (data ?? extra.params), extra.signal)
  }
  if (data instanceof FormData) {
    const file = data.get('file')
    if (!(file instanceof File) || file.size > 16 * 1024 * 1024) throw Error('文件缺失或超过 16 MB')
    const bytes = await new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onerror = () => reject(Error('读取失败'))
      reader.onload = () => resolve(String(reader.result).split(',')[1]!)
      reader.readAsDataURL(file)
    })
    data = { bytes, mime: file.type, type: data.get('type') }
  }
  check(repo, extra.signal)
  const answer = await repo.call<T>('service', { method, url, data, params: extra.params }).catch((e) => {
    throw Error(String(e))
  })
  if (url === '/file/upload' && repo === owner) {
    const uploaded = answer as { url: string }
    const file = data as { mime: string; bytes: string }
    account.media[uploaded.url] = 'data:' + file.mime + ';base64,' + file.bytes
  }
  check(repo, extra.signal)
  return answer
}
export const get = <T>(url: string, params?: unknown, opts?: Options) =>
  request<T>('GET', url, undefined, { ...opts, params })
export const put = <T>(url: string, data?: unknown, opts?: Options) => request<T>('PUT', url, data, opts)
export const post = <T>(url: string, data?: unknown, opts?: Options) => request<T>('POST', url, data, opts)
export const del = <T>(url: string, data?: unknown, params?: unknown) =>
  request<T>('DELETE', url, data, { params })
export async function download({ url }: { url: string }) {
  const raw = atob(await get<string>(url))
  return { blob: new Blob([Uint8Array.from(raw, (s) => s.charCodeAt(0))], { type: 'application/zip' }) }
}
export async function streamChat(
  payload: { question: string; noteId?: number; sessionId?: number | null },
  onDelta: (s: string) => void,
  signal?: AbortSignal,
) {
  const repo = current()
  check(repo, signal)
  await confirmSend('/ai/chat/stream', payload, signal)
  check(repo, signal)
  const channel = new Channel<{ delta?: string; sessionId?: number }>()
  let text = '',
    sessionId = payload.sessionId || undefined
  channel.onmessage = (frame) => {
    if (repo !== owner || signal?.aborted) return
    if (frame.sessionId) sessionId = frame.sessionId
    if (frame.delta) {
      text += frame.delta
      onDelta(frame.delta)
    }
  }
  const stop = () => void repo.call('cancel').catch(() => {})
  signal?.addEventListener('abort', stop, { once: true })
  try {
    await invoke('chat', { ...payload, session: repo.session, channel })
    check(repo, signal)
    return { text, sessionId }
  } finally {
    signal?.removeEventListener('abort', stop)
  }
}

export function setProfile(p: UserProfile, allow = automatic) {
  const config = aiPreferences(p.aiFeatureMap)
  automatic = allow && config.automatic
  account.profile = { ...p, aiFeatureMap: JSON.stringify({ ...config, automatic }) }
}
export function settings(p: UserProfile) {
  return {
    themeColor: p.themeColor || '#C06A46',
    themeMode: p.themeMode || 'light',
    noteBg: p.noteBg || 'paper',
    editorFont: p.editorFont || 'sans',
    weatherCity: p.weatherCity || '杭州',
    dailyGoal: p.dailyGoal ?? 1000,
    fontSize: p.fontSize || 16,
  }
}
function version(p: UserProfile) {
  return (p as UserProfile & { profileVersion?: string }).profileVersion
}
export function sameProfile(a: UserProfile, b: UserProfile) {
  const fields = (p: UserProfile) => [
    p.id,
    version(p),
    p.username,
    p.email,
    p.intro,
    p.avatar,
    settings(p),
    aiPreferences(p.aiFeatureMap),
  ]
  return JSON.stringify(fields(a)) === JSON.stringify(fields(b))
}
let snapshot: UserProfile | undefined
let signIn: (username: string, password: string) => Promise<void>
export function configureAuth(handler: typeof signIn) {
  signIn = handler
}
async function authenticate(username: string, password: string, registration?: unknown) {
  if (account.loading || owner) return
  account.loading = true
  try {
    if (registration) await invoke('workspace', { op: 'register', session: '', q: registration })
    await signIn(username, password)
  } catch (e) {
    throw Error(String(e))
  } finally {
    account.loading = false
  }
}
function loadMedia(p: UserProfile) {
  for (const path of [p.avatar, p.noteBg]) {
    if (!path?.startsWith('/upload/') || account.media[path]) continue
    const r = current()
    void r
      .call<string>('profileMedia', { path })
      .then((image) => {
        if (owner === r && [account.profile?.avatar, account.profile?.noteBg].includes(path))
          account.media[path] = image
      })
      .catch(() => {})
  }
}
export const mediaUrl = (path: string) => account.media[path] || ''

export const account = reactive({
  loading: false,
  login: (username: string, password: string) => authenticate(username, password),
  register: (data: Parameters<typeof import('../src/api').authApi.register>[0]) => authenticate(data.account, data.password, data),
  media: {} as Record<string, string>,
  profile: null as UserProfile | null,
  growth: null as Growth | null,
  growthError: '',
  get equippedTitle(): string {
    return this.growth?.customTitle || this.growth?.ranks?.[(this.growth?.equipped ?? 1) - 1]?.title || ''
  },
  applyGrowth(g: Growth) {
    this.growth = g
    this.growthError = ''
  },
  async refreshGrowth() {
    try {
      account.applyGrowth(await get<Growth>('/user/growth'))
    } catch (e) {
      account.growthError = String(e)
    }
  },
  changePassword(oldPassword: string, newPassword: string) {
    return put('/user/password', { oldPassword, newPassword })
  },
  async updateProfile(patch: Record<string, unknown>) {
    const old = snapshot
    if (!old || !sameProfile(old, await get<UserProfile>('/user/profile')))
      throw Error('网页资料已变化，请重新加载后核对')
    return this.saveProfile(old, patch)
  },
  async fetchProfile() {
    const p = await get<UserProfile>('/user/profile')
    snapshot = p
    setProfile(p)
    loadMedia(p)
    return p
  },
  async saveProfile(p: UserProfile, patch: Record<string, unknown>) {
    const updated = await put<UserProfile>('/user/profile', { ...patch, expectedVersion: version(p) })
    snapshot = updated
    setProfile(updated)
    return updated
  },
  async saveSettings(patch: Record<string, unknown>) {
    const before = snapshot
    const p = await get<UserProfile>('/user/profile')
    if (!before || !sameProfile(before, p)) throw Error('网页偏好已变化，请重新加载后比较')
    const allow = patch.aiAutomatic === true
    if (
      allow &&
      !automatic &&
      !confirm('启用后，停笔时将发送标题和光标附近文字给模型，可能产生费用。确认启用自动联想？')
    )
      throw Error('已取消开启自动联想')
    if (!automatic && patch.aiAutomatic === false && aiPreferences(p.aiFeatureMap).automatic)
      delete patch.aiAutomatic
    snapshot = await put<UserProfile>('/user/settings', {
      ...settings(p),
      ...patch,
      expectedVersion: version(before),
    })
    setProfile(snapshot, allow || automatic)
    if (!patch.featureModels)
      window.dispatchEvent(new CustomEvent('saved-appearance', { detail: settings(snapshot) }))
    return snapshot
  },
})
export function useUserStore() {
  return account
}
