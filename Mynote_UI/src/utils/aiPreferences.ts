export const modelGroups = [
  { title: '伴写', items: { completion: '猜你想写', continue: '续写' } },
  { title: '改写', items: { polish: '润色', expand: '扩写', shrink: '缩写' } },
  { title: '写作工具', items: { title: '拟题', summary: '摘要', consistency: '一致性检查', name: '起名', ending: '写结尾' } },
  { title: '其他内置功能', items: { chat: 'AI 对话', suggest: '推荐提问', diagram: '图表生成', reference: '文献筛选', agent: '委托写作助手' } },
] as const

export function aiPreferences(value?: string | null) {
  let raw
  try { raw = JSON.parse(value || '{}') } catch { raw = {} }
  const models: Record<string, number> = {}
  for (const { items } of modelGroups) {
    for (const key of Object.keys(items)) {
      const id = raw?.models?.[key]
      if (Number.isSafeInteger(id) && id > 0) models[key] = id
    }
  }
  return { toolbar: raw?.toolbar !== false, automatic: raw?.automatic === true, models }
}

// 其他标签页只需知道配置已变化，无需传递任何模型信息或正文。
export const preferenceSignal = 'mynote:ai-preferences'
export function notifyPreferences() {
  try { localStorage.setItem(preferenceSignal, String(Date.now())) } catch { /* 禁用本地存储 */ }
}

export function pauseDelay(before: string) {
  return /[。！？；，、：…,.!?;:]$/.test(before.trimEnd()) ? 800 : 1500
}

export function predictionInput(type: string, before: string) {
  if (!['insertText', 'insertCompositionText', 'insertFromComposition', 'insertParagraph', 'insertLineBreak'].includes(type)) return false
  return /(?:[\p{L}\p{N}].*?){4}/su.test(before.slice(-1200))
}

// 切换笔记会重建编辑器，自动请求额度仍按账号在本窗口内共享。
const requests: number[] = []
let owner: number | undefined
let retryAt = 0
export function predictionDelay(user: number, now = Date.now()) {
  return owner === user ? Math.max(0, retryAt - now) : 0
}

export function predictionFailed(user: number, now = Date.now()) {
  if (owner === user) retryAt = now + 30000
}

export function takePredictionSlot(user: number, now = Date.now()) {
  if (predictionDelay(user, now)) return false
  if (user !== owner) {
    owner = user
    requests.length = 0
  }
  while (requests.length && now - requests[0]! >= 60000) requests.shift()
  if (requests.length >= 6) return false
  requests.push(now)
  retryAt = now + 4000
  return true
}
