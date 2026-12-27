<script setup lang="ts">
import { computed } from 'vue'
import AppSelect from '@/components/common/AppSelect.vue'
import { useThemeStore } from '@/stores/theme'
import { clampFontSize, editorFont, EDITOR_FONTS, fontWheel, MIN_SIZE, MAX_SIZE } from '@/utils/editorFonts'
import '@/styles/editorFonts.css'

const theme = useThemeStore()
const fonts = EDITOR_FONTS.map(font => ({ value: font.key, label: font.name }))
const current = computed(() => editorFont(theme.editorFont))
const wheelStep = fontWheel()

function adjustSize(event: WheelEvent) {
  if (event.ctrlKey || event.metaKey || event.shiftKey || !event.deltaY || Math.abs(event.deltaX) > Math.abs(event.deltaY)) return
  // 到达上下限后允许继续滚动设置页。
  if (theme.fontSize === (event.deltaY > 0 ? MIN_SIZE : MAX_SIZE)) return
  event.preventDefault()
  theme.fontSize = clampFontSize(theme.fontSize + wheelStep(event))
}
</script>

<template>
  <div class="typography">
    <h3>编辑区字体</h3>
    <AppSelect data-guide="appearance" :model-value="theme.editorFont" :options="fonts" aria-label="编辑区字体"
      @update:model-value="theme.editorFont = editorFont($event).key">
      <template #label="{ option }">
        <span class="sample" :style="{ fontFamily: editorFont(option.value).stack }">
          {{ option.label }} <span aria-hidden="true">春风 Aa 123</span>
        </span>
      </template>
    </AppSelect>
    <p class="muted">马善政楷书、站酷小薇体和站酷快乐体已内置。其余字体若设备未安装，会使用相近字体。</p>
    <div class="size" @wheel="adjustSize">
      <h3>正文字号</h3>
      <input v-model.number="theme.fontSize" type="range" :min="MIN_SIZE" :max="MAX_SIZE"
        step="1" aria-label="编辑器字号" :aria-valuetext="theme.fontSize + ' 像素'" />
      <output class="metric">{{ theme.fontSize }} px</output>
      <button type="button" class="btn btn--sm btn--ghost" :disabled="theme.fontSize === 16"
        @click="theme.fontSize = 16">重置</button>
    </div>
    <div class="preview editor-paper" @wheel="adjustSize"
      :class="[theme.currentPatternClass, { 'editor-paper--image': theme.editorHasImage }]"
      :style="theme.editorBackgroundStyle">
      <div class="caption muted">
        <span>预览 · {{ current.name }}</span>
        <span>拖动滑块或在此滚动调节字号</span>
      </div>
      <p>窗外的雨落在梧桐叶上，笔尖也跟着慢了下来。<br />March 12 · A quiet afternoon.</p>
    </div>
  </div>
</template>

<style scoped>
.typography { display: grid; gap: 9px; min-width: 0; --select-height: 44px; }
h3 { font-size: 14px; font-weight: 600; }
.sample { display: inline-flex; align-items: baseline; gap: 18px; font-size: 17px; font-weight: 400; }
.sample span { color: var(--ink-3); font-size: 16px; }
.muted { font-size: 12px; line-height: 1.6; }
.size, .caption { display: flex; align-items: center; gap: 10px; }
.size { margin-top: 5px; }
.size input { flex: 1; min-width: 0; cursor: pointer; accent-color: var(--brand-base); }
output { font-size: 13px; color: var(--brand-text); white-space: nowrap; }
.preview { border: 1px solid var(--paper-line); border-radius: var(--r-md); padding: var(--sp-4); overflow: hidden; }
.caption { flex-wrap: wrap; row-gap: 2px; justify-content: space-between; margin-bottom: 8px; }
.preview p { font-family: var(--editor-font-family); font-size: var(--editor-font-size); line-height: 1.85; overflow-wrap: anywhere; }
</style>
