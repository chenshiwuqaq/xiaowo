import type { Status } from './repository'

export const kinds = {
  create: '新建',
  edit: '修改',
  trash: '回收',
  restore: '还原',
  conflict: '冲突',
  missing: '待核对',
  asset: '附件失败',
  invalid: '校验失败',
  retry: '等待回执',
  incoming: '正在接收',
  confirmed: '已同步',
  downloaded: '已下载',
}
export type SyncInfo = { kind: keyof typeof kinds; copies: string | null }
export type ReviewItem = SyncInfo & { id: number; uid: string; rev: number; title: string }

type Service = Pick<Status, 'protocol' | 'canPush' | 'writable' | 'online' | 'expired' | 'complete'>
export function serviceLabel(s: Service) {
  if (s.protocol === undefined) return s.online ? '模拟在线' : '模拟离线'
  if (s.protocol === 0) return '兼容模式 · 网页原文未更新'
  if (s.protocol !== 1) return '等待核对服务能力'
  if (!s.canPush) return '服务暂未开放写入'
  if (!s.writable) return '本账号自动上传已关闭'
  return '本账号已允许上传'
}
export function noteLabel(info: SyncInfo, s: Service, failed = false) {
  const k = info.kind
  if (k === 'conflict') return '有冲突待处理'
  if (k === 'missing') return '云端清单缺失 · 待核对'
  if (k === 'incoming' || k === 'asset' || k === 'invalid') return kinds[k]
  if (!s.online || s.expired || failed) return '已存本机'
  if (s.protocol === undefined) return k === 'downloaded' ? '已同步至模拟端' : '已存本机 · ' + kinds[k]
  if (k === 'downloaded') return '已下载'
  if (k === 'confirmed') return s.complete && s.protocol === 1 ? '已同步' : '已存本机'
  if (s.protocol === 0) return '已存本机 · 网页原文未更新'
  if (!s.writable) return serviceLabel(s)
  return k === 'retry' ? '等待回执' : '等待上传 · ' + kinds[k]
}
