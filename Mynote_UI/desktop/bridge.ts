import { Channel, invoke } from '@tauri-apps/api/core'
import { reactive } from 'vue'
import type { DesktopRepository } from './repository'
import type { UserProfile } from '../src/api/types'
import { aiPreferences } from '../src/utils/aiPreferences'

let owner: DesktopRepository | null = null
let automatic = false
export function bindAccount(repo: DesktopRepository | null) {
  owner = repo
  snapshot = undefined
  automatic = false
  account.profile = null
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
function confirmSend(url: string, payload: unknown) {
  const details =
    JSON.stringify(
      payload,
      (key, value) =>
        /api.?key|secret|password|token|authorization|ticket|confirmation/i.test(key) ? '已隐藏' : value,
      2,
    ) || ''
  if (
    !window.confirm(
      '确认发出在线请求？\n' +
        url +
        '\n包含笔记编号时服务可读取对应云端正文。模型或外部服务可能计费，发送后无法撤回。\n' +
        details.slice(0, 1600) +
        (details.length > 1600 ? '\n… 共 ' + details.length + ' 字符' : ''),
    )
  )
    throw Error('已取消请求')
}
async function request<T>(method: string, url: string, data?: unknown, extra: Options = {}): Promise<T> {
  const repo = current()
  check(repo, extra.signal)
  if (url === '/ai/completion' && !automatic) throw Error('本机未启用自动联想')
  if (
    /^\/ai\/(suggest|action|rewrite|references|knowledge|diagram|config\/test|tools\/(agent(\/resume)?|run|trial))$/.test(
      url,
    ) ||
    (method !== 'GET' && (/^\/(market|extensions)(\/|$)/.test(url) || url === '/ai/tools/mine'))
  ) {
    confirmSend(url, data instanceof FormData ? '上传所选插件包' : (data ?? extra.params))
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
    data = { bytes, mime: file.type }
  }
  check(repo, extra.signal)
  const answer = await repo.call<T>('service', { method, url, data, params: extra.params })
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
  confirmSend('/ai/chat/stream', payload)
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
export const account = reactive({
  profile: null as UserProfile | null,
  async fetchProfile() {
    const p = await get<UserProfile>('/user/profile')
    snapshot = p
    setProfile(p)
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
    snapshot = await put<UserProfile>('/user/settings', {
      ...settings(p),
      ...patch,
      expectedVersion: version(before),
    })
    setProfile(snapshot)
    return snapshot
  },
})
export function useUserStore() {
  return account
}
