<script setup lang="ts">
import { computed } from 'vue'
import { pluginKindInfo, type PluginKind } from './pluginKinds'

const props = defineProps<{ kind: PluginKind | null }>()
const emit = defineEmits<{ close: [] }>()

const info = computed(() => (props.kind ? pluginKindInfo(props.kind) : null))
</script>

<template>
  <div v-if="info" class="overlay" @click.self="emit('close')">
    <div class="dialog card anim-pop" role="dialog" aria-modal="true" :aria-label="`${info.label}用法示例`">
      <button class="dialog__close" type="button" aria-label="关闭" @click="emit('close')">×</button>
      <h2 class="dialog__title">{{ info.label }} · 用法示例</h2>
      <p class="muted dialog__sub">{{ info.summary }}</p>
      <div class="glossary">
        <p v-for="item in info.glossary" :key="item.term" class="glossary__item">
          <code>{{ item.term }}</code>
          <span>{{ item.text }}</span>
        </p>
      </div>
      <section v-for="example in info.examples" :key="example.title" class="example">
        <h3 class="example__title">{{ example.title }}</h3>
        <p v-if="example.intro" class="muted example__intro">{{ example.intro }}</p>
        <pre class="example__code"><code>{{ example.code }}</code></pre>
        <ul class="example__notes">
          <li v-for="note in example.notes" :key="note">{{ note }}</li>
        </ul>
      </section>
    </div>
  </div>
</template>

<style scoped>
.overlay {
  position: fixed;
  inset: 0;
  z-index: 70;
  display: grid;
  place-items: center;
  padding: var(--sp-4);
  background: color-mix(in srgb, #2b1a12 34%, transparent);
  backdrop-filter: blur(2px);
}

.dialog {
  position: relative;
  width: min(760px, 100%);
  max-height: 80vh;
  overflow-y: auto;
  padding: var(--sp-5);
  overflow-wrap: anywhere;
}

.dialog__close {
  position: absolute;
  top: var(--sp-3);
  right: var(--sp-3);
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: var(--r-md);
  background: transparent;
  color: var(--ink-3);
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
}

.dialog__close:hover {
  background: var(--brand-soft);
  color: var(--brand-text);
}

.dialog__title {
  font-size: 18px;
  padding-right: 32px;
}

.dialog__sub {
  margin-top: var(--sp-1);
  font-size: 13px;
  line-height: 1.7;
}

.glossary {
  margin-top: var(--sp-4);
  padding: var(--sp-3) var(--sp-4);
  display: grid;
  gap: 6px;
  border: 1px solid var(--paper-line);
  border-radius: var(--r-md);
  background: var(--brand-soft);
  font-size: 12.5px;
  line-height: 1.7;
}

.glossary__item {
  display: grid;
  grid-template-columns: minmax(90px, auto) minmax(0, 1fr);
  gap: var(--sp-2);
  align-items: baseline;
}

.glossary__item code {
  padding: 1px 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--brand-base) 10%, transparent);
  color: var(--brand-text);
  font-family: var(--font-mono);
  font-size: 12px;
  justify-self: start;
}

.example {
  margin-top: var(--sp-4);
  display: grid;
  gap: var(--sp-2);
}

.example__title {
  font-size: 14px;
  font-weight: 600;
}

.example__intro {
  font-size: 12.5px;
  line-height: 1.6;
}

.example__code {
  margin: 0;
  padding: 12px 14px;
  border-radius: var(--r-md);
  background: var(--paper-muted);
  border: 1px solid var(--paper-line-soft);
  font-family: var(--font-mono);
  font-size: 12.5px;
  line-height: 1.7;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.example__notes {
  margin: 0;
  padding-left: 18px;
  display: grid;
  gap: 4px;
  color: var(--ink-2);
  font-size: 12.5px;
  line-height: 1.7;
}

.example__notes li::marker {
  color: var(--brand-base);
}
</style>
