export const EDITOR_FONTS = [
  { key: 'sans', name: '清晰黑体', stack: 'var(--font-sans)' },
  { key: 'serif', name: '纸感宋体', stack: 'var(--font-serif)' },
  { key: 'kai', name: '手写楷体', stack: 'var(--font-kai)' },
  { key: 'round', name: '圆润手账', stack: 'var(--font-round)' },
  { key: 'mashan', name: '马善政楷书', stack: '"Ma Shan Zheng", var(--font-kai)' },
  { key: 'xiaowei', name: '站酷小薇体', stack: '"ZCOOL XiaoWei", var(--font-serif)' },
  { key: 'kuaile', name: '站酷快乐体', stack: '"ZCOOL KuaiLe", var(--font-round)' },
  { key: 'fangsong', name: '仿宋', stack: '"FangSong", "STFangsong", var(--font-serif)' },
  { key: 'deng', name: '等线', stack: '"DengXian", "STXihei", var(--font-sans)' },
  { key: 'hei', name: '经典黑体', stack: '"SimHei", "Heiti SC", var(--font-sans)' },
  { key: 'lishu', name: '隶书', stack: '"LiSu", "STLiti", var(--font-serif)' },
  { key: 'xingkai', name: '华文行楷', stack: '"STXingkai", "Xingkai SC", var(--font-kai)' },
  { key: 'zhongsong', name: '华文中宋', stack: '"STZhongsong", "STSong", var(--font-serif)' },
  { key: 'xinwei', name: '华文新魏', stack: '"STXinwei", "Weibei SC", var(--font-kai)' },
  { key: 'mono', name: '等宽笔记', stack: 'var(--font-mono), var(--font-sans)' },
  { key: 'georgia', name: 'Georgia', stack: 'Georgia, "Times New Roman", var(--font-serif)' },
] as const

export type EditorFontKey = typeof EDITOR_FONTS[number]['key']

export function editorFont(value: unknown) {
  return EDITOR_FONTS.find(font => font.key === value) ?? EDITOR_FONTS[0]
}

export const MIN_SIZE = 12
export const MAX_SIZE = 24

export function clampFontSize(size: number) {
  return Number.isFinite(size) ? Math.min(MAX_SIZE, Math.max(MIN_SIZE, Math.round(size))) : 16
}

// 一格鼠标滚轮调整 1px。触控板的小幅移动累计后再调整，避免一次滑到底。
export function fontWheel() {
  let last = -Infinity
  let travel = 0
  return (event: Pick<WheelEvent, 'deltaY' | 'deltaMode' | 'timeStamp'>) => {
    const delta = event.deltaY
    if (event.timeStamp - last > 250 || travel * delta < 0) travel = 0
    last = event.timeStamp
    travel += delta
    if (!event.deltaMode && Math.abs(travel) < 40) return 0
    travel = 0
    return -Math.sign(delta)
  }
}
