<script setup lang="ts">
import type { MascotKey } from '@/stores/theme'
defineProps<{ kind: MascotKey }>()
</script>

<template>
  <span class="art" :class="kind" aria-hidden="true">
    <svg v-if="kind === 'none'" width="24" height="24" viewBox="0 0 24 24" stroke="currentColor" fill="none">
      <circle cx="12" cy="12" r="9" /><path d="M6 18 18 6" />
    </svg>
  </span>
</template>

<style scoped>
.art {
  display: grid;
  place-items: center;
  width: var(--art-size, 60px);
  aspect-ratio: 1;
  background: url('../assets/companions.png') no-repeat 0 0 / 200% 200%;
  pointer-events: none;
}
.bird { background-position: 100% 0; }
.nest { background-position: 0 100%; }
.rabbit { background-position: 100% 100%; }
.none { background: none; color: var(--ink-3); }
@media (prefers-reduced-motion: no-preference) {
  .alive { animation: drift 5s ease-in-out infinite; }
  .alive.lantern { animation-name: sway; transform-origin: 50% 10%; }
}
@keyframes drift { 50% { transform: translateY(-5px); } }
@keyframes sway { 0%, 100% { transform: rotate(-4deg); } 50% { transform: rotate(4deg); } }
</style>
