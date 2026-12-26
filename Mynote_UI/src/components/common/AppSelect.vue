<script setup lang="ts">
/**
 * 站内统一样式的下拉选择。
 *
 * 不使用浏览器原生 select：触发按钮沿用 .field 的纸面外观，选项面板由 Vue 渲染并
 * Teleport 到 body 上用 fixed 定位悬浮展开，不会把页面内容往下挤，也不会被弹窗裁剪。
 * 支持说明文字、键盘操作（↑/↓/Enter/Esc）与点击外部关闭。
 */
import { computed, nextTick, ref, useId, watch } from 'vue'

interface SelectOption {
  value: string | number
  label: string
  hint?: string
  disabled?: boolean
}

const props = withDefaults(
  defineProps<{
    modelValue?: string | number
    options: readonly SelectOption[]
    editable?: boolean
    required?: boolean
    ariaLabel?: string
    placeholder?: string
    disabled?: boolean
  }>(),
  { ariaLabel: '', placeholder: '请选择', disabled: false },
)
const emit = defineEmits<{ 'update:modelValue': [value: string | number] }>()

const listId = useId()
const query = ref('')
const invalid = ref(false)
const visible = computed(() => {
  const search = query.value.trim().toLowerCase()
  if (!props.editable || !search) return props.options
  return props.options.filter(o => o.label.toLowerCase().includes(search))
})
const open = ref(false)
const highlight = ref(-1)
const root = ref<HTMLElement | null>(null)
const trigger = ref<HTMLButtonElement | HTMLInputElement | null>(null)
const menu = ref<HTMLElement | null>(null)
const menuStyle = ref<Record<string, string>>({})

const current = computed(() => props.options.find((o) => o.value === props.modelValue) ?? null)

const missing = computed(() => !current.value || current.value.disabled || current.value.value === '')
const typed = computed({
  get: () => String(props.modelValue ?? ''),
  set(value: string) {
    emit('update:modelValue', value)
    query.value = value
    if (visible.value.length) openMenu()
    else closeMenu()
    highlight.value = -1
  },
})

function onInvalid(event: Event) {
  invalid.value = true
  const input = event.target as HTMLInputElement
  if (input.form?.querySelector(':invalid') === input) trigger.value?.focus()
}

function enabledIndexes() {
  return visible.value
    .map((o, i) => ({ option: o, index: i }))
    .filter(({ option }) => !option.disabled)
    .map(({ index }) => index)
}

function positionMenu() {
  const el = trigger.value
  if (!el) return
  const rect = el.getBoundingClientRect()
  const gap = 6
  const margin = 8
  const spaceBelow = window.innerHeight - rect.bottom - gap - margin
  const spaceAbove = rect.top - gap - margin
  const openUp = spaceBelow < 160 && spaceAbove > spaceBelow
  const maxHeight = Math.max(96, Math.min(280, openUp ? spaceAbove : spaceBelow))
  const width = Math.min(Math.max(rect.width, 168), window.innerWidth - 2 * margin)
  const style: Record<string, string> = {
    left: `${Math.max(margin, Math.min(rect.left, window.innerWidth - width - margin))}px`,
    width: `${width}px`,
    maxHeight: `${maxHeight}px`,
  }
  if (openUp) style.bottom = `${window.innerHeight - rect.top + gap}px`
  else style.top = `${rect.bottom + gap}px`
  menuStyle.value = style
}

function revealHighlight() {
  const list = menu.value
  const row = list?.children[highlight.value] as HTMLElement | undefined
  if (!list || !row) return
  const bottom = row.offsetTop + row.offsetHeight
  if (row.offsetTop < list.scrollTop) list.scrollTop = row.offsetTop
  else if (bottom > list.scrollTop + list.clientHeight) list.scrollTop = bottom - list.clientHeight
}

function openMenu() {
  if (props.disabled || (props.editable && !visible.value.length)) return
  // 在挂载菜单之前测量，避免临时滚动条造成触发框偏移。
  positionMenu()
  open.value = true
  const active = visible.value.findIndex((o) => o.value === props.modelValue && !o.disabled)
  highlight.value = active >= 0 || props.editable ? active : (enabledIndexes()[0] ?? -1)
  void nextTick(revealHighlight)
}

function closeMenu() {
  open.value = false
  query.value = ''
}

function toggle() {
  if (open.value) closeMenu()
  else openMenu()
}

function choose(option: SelectOption) {
  if (option.disabled) return
  if (option.value !== props.modelValue) emit('update:modelValue', option.value)
  closeMenu()
  void nextTick(() => trigger.value?.focus())
}

function move(step: number) {
  const indexes = enabledIndexes()
  if (!indexes.length) return
  const at = highlight.value < 0 && step < 0 ? 0 : indexes.indexOf(highlight.value)
  highlight.value = indexes[(at + step + indexes.length) % indexes.length] ?? indexes[0]!
}

function onKeydown(event: KeyboardEvent) {
  if (props.disabled || event.isComposing) return
  if (props.editable && ['Home', 'End', ' '].includes(event.key)) return
  switch (event.key) {
    case 'ArrowDown':
      event.preventDefault()
      if (!open.value) openMenu()
      else move(1)
      break
    case 'ArrowUp':
      event.preventDefault()
      if (!open.value) openMenu()
      else move(-1)
      break
    case 'Home':
      if (!open.value) break
      event.preventDefault()
      highlight.value = enabledIndexes()[0] ?? -1
      break
    case 'End':
      if (!open.value) break
      event.preventDefault()
      highlight.value = enabledIndexes().at(-1) ?? -1
      break
    case 'Enter':
    case ' ':
      if (props.editable && (!open.value || highlight.value < 0)) return
      event.preventDefault()
      if (open.value) {
        const option = visible.value[highlight.value]
        if (option) choose(option)
      } else {
        openMenu()
      }
      break
    case 'Escape':
      if (open.value) {
        event.preventDefault()
        event.stopPropagation()
        closeMenu()
        trigger.value?.focus()
      }
      break
    case 'Tab':
      closeMenu()
      break
    default:
      return
  }
  if (open.value) void nextTick(revealHighlight)
}

function onDocumentPointerDown(event: PointerEvent) {
  if (!open.value) return
  const target = event.target as Node
  if (root.value?.contains(target) || menu.value?.contains(target)) return
  closeMenu()
}

function onDocumentScroll(event: Event) {
  if (!open.value) return
  const target = event.target
  if (target instanceof Node && (menu.value?.contains(target) || root.value?.contains(target))) return
  closeMenu()
}

function onWindowResize() {
  if (open.value) positionMenu()
}

watch(
  visible,
  () => {
    if (!open.value) return
    if (props.editable && !visible.value.length) return closeMenu()
    if (highlight.value >= 0 && (!visible.value[highlight.value] || visible.value[highlight.value]?.disabled)) {
      highlight.value = enabledIndexes()[0] ?? -1
    }
  },
)

watch(
  () => props.disabled,
  (disabled) => {
    if (disabled) closeMenu()
  },
)

watch(missing, () => { invalid.value = false })
watch(open, (isOpen, _, cleanup) => {
  if (!isOpen) return
  document.addEventListener('pointerdown', onDocumentPointerDown)
  document.addEventListener('scroll', onDocumentScroll, true)
  window.addEventListener('resize', onWindowResize)
  cleanup(() => {
    document.removeEventListener('pointerdown', onDocumentPointerDown)
    document.removeEventListener('scroll', onDocumentScroll, true)
    window.removeEventListener('resize', onWindowResize)
  })
})
</script>

<template>
  <div ref="root" class="app-select" :class="{ 'is-open': open, 'is-disabled': disabled, 'is-invalid': invalid }" @keydown="onKeydown">
    <input
      v-if="editable"
      ref="trigger"
      v-model="typed"
      class="field app-select__trigger app-select__input"
      role="combobox"
      spellcheck="false"
      autocomplete="off"
      aria-autocomplete="list"
      :aria-expanded="open"
      :aria-controls="open ? listId : undefined"
      :aria-activedescendant="open && highlight >= 0 ? listId + '-' + highlight : undefined"
      :aria-label="ariaLabel || undefined"
      :placeholder="placeholder"
      :disabled="disabled"
      :required="required"
      @click="openMenu"
    />
    <button
      v-else
      ref="trigger"
      role="combobox"
      :aria-controls="open ? listId : undefined"
      :aria-activedescendant="open && highlight >= 0 ? listId + '-' + highlight : undefined"
      :aria-required="required"
      :aria-invalid="invalid"
      type="button"
      class="field app-select__trigger"
      :disabled="disabled"
      aria-haspopup="listbox"
      :aria-expanded="open"
      :aria-label="ariaLabel || undefined"
      @click="toggle"
    >
      <span class="app-select__value" :class="{ 'is-placeholder': !current }">
        <slot v-if="current" name="label" :option="current">{{ current.label }}</slot>
        <template v-else>{{ placeholder }}</template>
      </span>
    </button>
    <svg v-if="!editable || options.length" class="app-select__caret" viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <path d="M4 6l4 4 4-4" />
    </svg>
    <!-- 沿用表单必填校验，错误信息显示在对应控件下方。 -->
    <input v-if="required && !editable" class="app-select__validation" autocomplete="off" tabindex="-1" aria-hidden="true"
      required :disabled="disabled" :value="missing ? '' : 'ok'" @invalid.prevent="onInvalid" />
    <small v-if="invalid" class="app-select__error">请选择{{ ariaLabel || '一个选项' }}</small>
    <Teleport to="body">
      <div
        v-if="open"
        ref="menu"
        :id="listId"
        @mousedown.prevent
        class="app-select__menu"
        :style="menuStyle"
        role="listbox"
        :aria-label="ariaLabel || undefined"
        @keydown="onKeydown"
      >
        <div v-if="!visible.length" class="app-select__option" role="option" aria-disabled="true">暂无可选项</div>
        <button
          v-for="(option, index) in visible"
          :key="option.value"
          :id="listId + '-' + index"
          type="button"
          class="app-select__option"
          :class="{
            'is-selected': option.value === modelValue,
            'is-highlighted': index === highlight,
          }"
          role="option"
          :aria-selected="option.value === modelValue"
          :disabled="option.disabled"
          tabindex="-1"
          @click="choose(option)"
          @pointermove="highlight = index"
        >
          <span class="app-select__label"><slot name="label" :option="option">{{ option.label }}</slot></span>
          <small v-if="option.hint" class="app-select__hint">{{ option.hint }}</small>
        </button>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.app-select {
  position: relative;
  min-width: 0;
  max-width: 100%;
}

.app-select__trigger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  height: var(--select-height, 36px);
  padding-right: 34px;
  width: 100%;
  min-width: 0;
  cursor: pointer;
  text-align: left;
}

.app-select__input { cursor: text; }
.app-select__validation {
  position: absolute;
  inset: 0 auto auto 0;
  width: 1px;
  height: 1px;
  pointer-events: none;
  opacity: 0;
}
.app-select__error { display: block; margin-top: 4px; font-size: 12px; color: var(--danger); }
.app-select.is-invalid .app-select__trigger { border-color: var(--danger); }

.app-select__trigger:hover,
.app-select.is-open .app-select__trigger {
  border-color: var(--brand-line);
}

.app-select.is-open .app-select__trigger {
  border-color: var(--brand-base);
  box-shadow: 0 0 0 3px var(--brand-soft);
}

.app-select.is-disabled .app-select__trigger {
  opacity: 0.6;
  cursor: not-allowed;
}

.app-select__value {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.app-select__value.is-placeholder {
  color: var(--ink-4);
}

.app-select__caret {
  position: absolute;
  right: 11px;
  top: calc(var(--select-height, 36px) / 2 - 7px);
  pointer-events: none;
  color: var(--ink-3);
  transition: transform var(--dur-fast) var(--ease);
}

.app-select.is-open .app-select__caret {
  transform: rotate(180deg);
}

.app-select__menu {
  position: fixed;
  z-index: 3000;
  grid-template-columns: minmax(0, 1fr);
  overscroll-behavior: contain;
  box-sizing: border-box;
  padding: 4px;
  display: grid;
  gap: 2px;
  overflow-y: auto;
  background: var(--paper-raised);
  border: 1px solid var(--paper-line);
  border-radius: var(--r-md);
  box-shadow: var(--sh-2);
}

.app-select__option {
  display: grid;
  gap: 1px;
  min-width: 0;
  overflow-wrap: anywhere;
  width: 100%;
  padding: 7px 10px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--ink-2);
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.app-select__option.is-highlighted {
  background: var(--brand-soft);
  color: var(--brand-text);
}

.app-select__option.is-selected .app-select__label {
  font-weight: 600;
  color: var(--brand-text);
}

.app-select__option:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.app-select__label {
  font-size: 13px;
  line-height: 1.5;
}

.app-select__hint {
  color: var(--ink-3);
  font-size: 11.5px;
  line-height: 1.5;
}
</style>
