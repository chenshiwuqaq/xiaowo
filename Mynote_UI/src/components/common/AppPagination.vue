<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{
    page: number
    pageCount: number
    total?: number
  }>(),
  { total: undefined },
)
const emit = defineEmits<{ 'update:page': [page: number] }>()

/** 页码列表：首尾页 + 当前页附近，间隔用省略号。 */
const pages = computed<(number | '…')[]>(() => {
  const count = Math.max(1, props.pageCount)
  if (count <= 1) return []
  const current = Math.min(Math.max(1, props.page), count)
  const wanted = new Set<number>([1, count, current - 1, current, current + 1])
  if (current <= 3) {
    wanted.add(2)
    wanted.add(3)
  }
  if (current >= count - 2) {
    wanted.add(count - 1)
    wanted.add(count - 2)
  }
  const sorted = [...wanted].filter((n) => n >= 1 && n <= count).sort((a, b) => a - b)
  const result: (number | '…')[] = []
  let previous = 0
  for (const n of sorted) {
    if (n - previous > 1) result.push('…')
    result.push(n)
    previous = n
  }
  return result
})

function go(page: number) {
  if (page < 1 || page > props.pageCount || page === props.page) return
  emit('update:page', page)
}
</script>

<template>
  <nav v-if="pageCount > 1" class="pager" aria-label="分页">
    <button type="button" class="btn btn--sm" :disabled="page <= 1" @click="go(page - 1)">上一页</button>
    <template v-for="(item, index) in pages" :key="index">
      <span v-if="item === '…'" class="pager__ellipsis muted">…</span>
      <button
        v-else
        type="button"
        class="btn btn--sm"
        :class="{ 'btn--primary': item === page }"
        :aria-current="item === page ? 'page' : undefined"
        @click="go(item)"
      >
        {{ item }}
      </button>
    </template>
    <button type="button" class="btn btn--sm" :disabled="page >= pageCount" @click="go(page + 1)">下一页</button>
    <span class="pager__info muted">
      第 {{ page }} / {{ pageCount }} 页<template v-if="total != null"> · 共 {{ total }} 个</template>
    </span>
  </nav>
</template>

<style scoped>
.pager {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 6px;
  margin-top: var(--sp-2);
}

.pager__ellipsis {
  padding: 0 2px;
}

.pager__info {
  margin-left: 4px;
  font-size: 12px;
}
</style>
