<script setup lang="ts">
import { useThemeStore } from '@/stores/theme'
import CompanionArt from './CompanionArt.vue'

withDefaults(defineProps<{ side?: 'left' | 'right' }>(), { side: 'right' })
const theme = useThemeStore()
</script>

<template>
  <CompanionArt v-if="theme.mascot !== 'none'" :kind="theme.mascot" class="mascot alive" :class="side" />
</template>

<style scoped>
.mascot {
  --art-size: clamp(68px, (100vw - 1200px) / 2, 116px);
  position: fixed;
  bottom: 22px;
  z-index: 5;
}
.right { right: 10px; }
.left { left: 10px; }
@media (max-width: 1320px) {
  .mascot { position: static; align-self: end; margin: 0 0 0 auto; --art-size: 84px; }
  .left { margin: 0 auto 0 0; }
}
</style>
