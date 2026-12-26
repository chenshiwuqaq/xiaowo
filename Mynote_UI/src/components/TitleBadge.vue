<script setup lang="ts">
defineProps<{ tier: number; label: string; compact?: boolean }>()

// 同一支羽笔，从青苗、碧水、靛蓝、紫藤到鎏金。
const colors = ['#679269', '#40885c', '#258578', '#247e92', '#4d75bb',
  '#7459bf', '#9c4fa4', '#bd536e', '#cb702e', '#c69122']
</script>

<template>
  <span class="badge" :class="{ compact, ornate: tier >= 7, gold: tier === 10 }"
    :style="{ '--accent': colors[tier - 1] }">
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
      stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <path d="M5 18C5 10 10 4 21 3c0 4-1 7-3 9l-5 1 3 1c-2 3-6 4-11 4Z" fill="currentColor" fill-opacity=".16" />
      <path d="M3 21 15 9" />
      <path v-if="tier >= 4" d="M5 3v4M3 5h4" />
      <path v-if="tier >= 7" d="M19 16v6M16 19h6" />
    </svg>
    {{ label }}
  </span>
</template>

<style scoped>
.badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 4px 10px;
  font-weight: 600;
  font-size: 13px;
  letter-spacing: .04em;
  line-height: 1.4;
  white-space: nowrap;
  color: color-mix(in srgb, var(--accent) 52%, var(--ink));
  background: linear-gradient(110deg, color-mix(in srgb, var(--accent) 18%, var(--paper-surface)),
    color-mix(in srgb, var(--accent) 5%, var(--paper-surface)));
  border: 1px solid color-mix(in srgb, var(--accent) 44%, var(--paper-surface));
  border-radius: 14px 5px;
}
svg { width: 1.18em; height: 1.18em; }
.ornate { box-shadow: inset 0 0 0 2px var(--paper-surface), 0 1px 5px color-mix(in srgb, var(--accent) 20%, transparent); }
.gold { color: #61380b; background: linear-gradient(110deg, #ffdb86, #fff4c5 42%, #f3bf56); border-color: #c69122; }
.compact { font-size: 11px; padding: 1px 7px; gap: 3px; border-radius: 10px 3px; }
</style>
