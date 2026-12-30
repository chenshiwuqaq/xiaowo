<script setup lang="ts">
import { computed } from 'vue'
const props = defineProps<{ icon?: string }>()
const kind = computed(() => props.icon || '')
const image = computed(() => /^(https?:\/\/|\/)/.test(kind.value) || /\.(svg|png|gif|webp)$/i.test(kind.value))
</script>

<template>
  <img v-if="image" :src="kind" alt="" />
  <svg v-else viewBox="0 0 64 64" fill="none" stroke-width="3" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <g v-if="kind.includes('clear') || kind === 'partly_cloudy'" :transform="kind === 'clear' ? '' : 'translate(0 1) scale(.7)'">
      <circle cx="32" cy="32" r="16" fill="#ffcc76" stroke="#efad51" />
      <path v-for="i in 8" :key="i" :transform="'rotate(' + i * 45 + ' 32 32)'" d="M32 4v5" stroke="#efad51" />
    </g>
    <path v-if="kind !== 'clear'" d="M17 42a10 10 0 1 1 1-20 15 15 0 0 1 29 3 9 9 0 1 1 1 17Z" fill="#edf4f6" stroke="#90aaba" />
    <path v-if="kind.includes('thunder')" d="M33 36 23 49h9l-3 11 13-15h-9l5-9Z" fill="#ffd276" stroke="#da9d40" stroke-width="1.6" />
    <g v-else-if="kind.includes('snow')" fill="#80b1cc">
      <circle cx="19" cy="52" r="2.8" /><circle cx="31" cy="57" r="2.8" /><circle cx="44" cy="51" r="2.8" />
    </g>
    <path v-else-if="/rain|drizzle|shower/.test(kind)" d="m22 49-3 6m15-6-4 9m16-9-3 6" stroke="#6da4c6" />
    <path v-else-if="kind === 'fog'" d="M12 49h30m-20 7h30" stroke="#90aaba" />
  </svg>
</template>
