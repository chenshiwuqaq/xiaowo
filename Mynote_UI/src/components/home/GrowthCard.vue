<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useUserStore } from '@/stores/user'
import { userApi } from '@/api'
import TitleBadge from '@/components/TitleBadge.vue'

const user = useUserStore()
const g = computed(() => user.growth)
const busy = ref(false)
const error = ref('')
const next = computed(() => g.value?.ranks[g.value.level])
const progress = computed(() => {
  const state = g.value
  if (!state || !next.value) return 100
  const start = state.ranks[state.level - 1]?.threshold ?? 0
  return 100 * (state.xp - start) / (next.value.threshold - start)
})
const dayIndex = computed(() => {
  const state = g.value
  if (!state) return 0
  return Math.min(state.streak - Number(state.checkedIn), state.rewards.length - 1)
})

// 页面跨过北京时间零点时，重新向服务器确认连签和当天额度。
let timer: ReturnType<typeof setTimeout>
watch(() => g.value?.today, day => {
  clearTimeout(timer)
  if (!day) return
  const midnight = Date.parse(day + 'T00:00:00+08:00') + 86400000
  timer = setTimeout(() => void user.refreshGrowth(), Math.max(1000, midnight - Date.now() + 500))
}, { immediate: true })
onBeforeUnmount(() => clearTimeout(timer))

async function checkIn() {
  if (busy.value || g.value?.checkedIn) return
  busy.value = true
  error.value = ''
  try {
    user.applyGrowth(await userApi.checkIn())
  } catch (e) {
    error.value = e instanceof Error ? e.message : '签到失败，请重试'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section v-if="g" class="card growth" aria-label="写作成长">
    <div class="level">
      <div class="line">
        <strong>Lv.{{ g.level }}</strong>
        <RouterLink to="/settings?section=growth" aria-label="管理头衔">
          <TitleBadge :tier="g.equipped" :label="user.equippedTitle" />
        </RouterLink>
        <span class="total">{{ g.xp.toLocaleString() }} 经验</span>
      </div>
      <div class="track" role="progressbar" aria-label="升级进度" :aria-valuenow="Math.round(progress)">
        <i :style="{ width: progress + '%' }" />
      </div>
      <div class="line hint">
        <span v-if="next">再得 {{ next.threshold - g.xp }} 经验解锁「{{ next.title }}」</span>
        <span v-else>已满级 · 可以自定义头衔</span>
        <RouterLink to="/settings?section=growth">查看头衔 ›</RouterLink>
      </div>
    </div>

    <div class="writing">
      <div>今日写作 <b>+{{ Math.floor(g.writingWords / g.wordsPerXp) }}</b> / {{ g.dailyLimit }} 经验</div>
      <p class="hint" v-if="g.writingWords >= g.dailyLimit * g.wordsPerXp">今日写作经验已领满</p>
      <p class="hint" v-else>每 {{ g.wordsPerXp }} 字得 1 点，再写 {{ g.wordsPerXp - g.writingWords % g.wordsPerXp }} 字得下一点</p>
    </div>

    <div class="check">
      <div class="line">
        <strong>连续签到 {{ g.streak }} 天</strong>
        <button type="button" class="btn btn--sm" :class="{ 'btn--primary': !g.checkedIn }"
          :disabled="busy || g.checkedIn" @click="checkIn">
          {{ busy ? '签到中…' : g.checkedIn ? '✓ 已签到' : '今日签到' }} +{{ g.rewards[dayIndex] }}
        </button>
      </div>
      <div class="days" aria-label="连签奖励，第七天起每天领取最高奖励">
        <span v-for="(reward, i) in g.rewards" :key="i"
          :class="{ done: i < g.streak, today: i === dayIndex && !g.checkedIn }"
          :title="`连签第 ${i + 1} 天${i === g.rewards.length - 1 ? '及以后' : ''}，+${reward} 经验`">
          <b>{{ i < g.streak ? '✓' : '+' }}{{ reward }}</b>
          {{ i + 1 }}天{{ i === g.rewards.length - 1 ? '+' : '' }}
        </span>
      </div>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
    </div>
  </section>
  <p v-else-if="user.growthError" role="alert">{{ user.growthError }}
    <button class="btn btn--sm" @click="user.refreshGrowth">重新加载</button>
  </p>
</template>

<style scoped>
.growth {
  display: grid;
  grid-template-columns: minmax(260px, 1fr) auto minmax(314px, 1.16fr);
  align-items: center;
  gap: clamp(20px, 3vw, 42px);
  background: linear-gradient(110deg, var(--brand-soft), var(--paper-surface) 45%);
  border-color: var(--brand-line);
}
.line { display: flex; align-items: center; gap: 10px; justify-content: space-between; }
.level .line:first-child { flex-wrap: wrap; }
.level strong { font-size: 19px; color: var(--brand-text); }
.total { margin-left: auto; white-space: nowrap; font-size: 13px; font-weight: 600; }
.track { height: 7px; margin: 12px 0 8px; border-radius: 8px; background: var(--paper-line); }
.track i {
  display: block; height: 100%; border-radius: inherit;
  background: linear-gradient(90deg, var(--peach), var(--brand-base));
  transition: width .4s var(--ease);
}
.hint { font-size: 12px; color: var(--ink-2); flex-wrap: wrap; gap: 4px; }
a:hover { text-decoration: underline; }
.writing { border-inline-start: 1px solid var(--paper-line); padding-left: 24px; font-size: 13px; }
.writing b { color: var(--brand-text); font-size: 19px; margin-left: 4px; }
.days { display: grid; grid-template-columns: repeat(7,minmax(0,1fr)); gap: 5px; margin-top: 9px; }
.days span {
  display: grid; text-align: center; padding: 4px 0; line-height: 1.5; font-size: 11px;
  color: var(--ink-2); background: var(--paper-raised); border-radius: 8px; border: 1px solid transparent;
}
.days b { font-size: 12px; font-variant-numeric: tabular-nums; }
.days .done { color: var(--brand-text); background: var(--brand-soft-strong); }
.days .today { border-color: var(--brand-base); color: var(--brand-text); background: var(--brand-soft); }
.check button:disabled { opacity: 1; color: var(--brand-text); }
.error { color: var(--danger); }
@media (max-width: 960px) {
  .growth { grid-template-columns: 1fr 1fr; gap: 10px 24px; }
  .writing { border: 0; padding: 0; }
  .check { grid-column: 2; grid-row: 1 / span 2; }
}
@media (max-width: 720px) {
  .growth { grid-template-columns: minmax(0, 1fr); padding: 16px; }
  .check { grid-column: auto; grid-row: auto; border-top: 1px solid var(--paper-line); padding-top: 12px; }
  .line { flex-wrap: wrap; }
  .level .line:first-child { gap: 5px; }
  .level :deep(.badge) { padding-inline: 5px; font-size: 11px; }
  .level strong { font-size: 16px; }
}
</style>
