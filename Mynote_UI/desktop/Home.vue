<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { DesktopRepository, Status } from './repository'
import type { HomeOverview } from '../src/api/types'
import HeatCalendar from '../src/components/home/HeatCalendar.vue'
import TrendSpark from '../src/components/home/TrendSpark.vue'

type Card = { id: number; uid: string; title: string; modified: number }
type Stats = Pick<HomeOverview, 'todayWords' | 'dailyGoal' | 'weather' | 'trend' | 'wordCalendar'> & {
  updated: number
}
type HomeData = { recent: Card[]; pinned: Card[]; stats: Stats | null; estimate: number }
const props = defineProps<{ repo: DesktopRepository; status: Status; busy: boolean }>()
const emit = defineEmits<{ open: [note: Card]; equip: [rank: number]; checkin: [] }>()
const data = ref<HomeData>()
const stats = computed(() => data.value?.stats)
const growth = computed(() => (props.status.growth?.ranks?.length ? props.status.growth : null))
const now = ref(new Date())
const greeting = computed(() =>
  now.value.getHours() < 6
    ? '夜深了'
    : now.value.getHours() < 12
      ? '早上好'
      : now.value.getHours() < 18
        ? '下午好'
        : '晚上好',
)
const loading = ref(false),
  error = ref('')
const online = computed(() => props.repo.account === 3 && props.status.online && !props.status.expired)
const timer = setInterval(() => (now.value = new Date()), 1000)
onBeforeUnmount(() => clearInterval(timer))
async function refresh() {
  if (!data.value || !online.value || loading.value || props.busy) return
  loading.value = true
  error.value = ''
  try {
    data.value.stats = await props.repo.call<Stats>('overview')
  } catch (e) {
    error.value = String(e)
  } finally {
    loading.value = false
  }
}
onMounted(async () => {
  try {
    data.value = await props.repo.call<HomeData>('home')
    void refresh()
  } catch (e) {
    error.value = String(e)
  }
})
</script>
<template>
  <h2>{{ greeting }}，{{ status.name || (repo.account === 1 ? '小禾' : '小满') }}</h2>
  <p>
    {{ now.toLocaleString('zh-CN') }}　<template v-if="stats?.weather"
      >{{ stats.weather.city }} · {{ stats.weather.weatherText }} {{ stats.weather.temperature }}°C</template
    >
  </p>
  <div class="sides" v-if="data">
    <div v-for="(title, key) in { recent: '最近在写', pinned: '置顶笔记' }" :key="key">
      <strong>{{ title }}</strong>
      <p v-if="!data[key].length">暂无本机记录</p>
      <button v-for="n in data[key]" :key="n.uid" @click="emit('open', n)">
        {{ n.title || '未命名笔记' }}
      </button>
    </div>
  </div>
  <p v-if="error" role="status">{{ error }} · 本机笔记仍可打开</p>
  <hr />
  <p v-if="data">本机待提交手写估算 {{ data.estimate }} 字 · 已提交待核算 {{ status.held }} 份</p>
  <section v-if="growth">
    <strong
      >Lv.{{ growth.level }} · {{ growth.customTitle || growth.ranks[growth.equipped - 1]?.title }}　{{
        growth.xp
      }}
      XP</strong
    >
    <span v-if="growth.ranks[growth.level]"
      >　距下一级 {{ growth.ranks[growth.level]!.threshold - growth.xp }} XP</span
    >
    <p>服务器确认于 {{ growth.today }} · 连续签到 {{ growth.streak }} 天</p>
    <select
      aria-label="佩戴头衔"
      :value="growth.automatic ? 0 : growth.equipped"
      :disabled="busy || loading || !online"
      @change="emit('equip', Number(($event.target as HTMLSelectElement).value))"
    >
      <option :value="0">自动佩戴</option>
      <option v-for="(rank, i) in growth.ranks.slice(0, growth.level)" :key="i" :value="i + 1">
        {{ rank.title }}
      </option>
    </select>
    <button :disabled="busy || loading || !online || growth.checkedIn" @click="emit('checkin')">
      {{ growth.checkedIn ? '已签到' : '在线签到' }}
    </button>
  </section>
  <button v-if="repo.account === 3" :disabled="busy || !online || loading" @click="refresh">
    {{ loading ? '更新中…' : '刷新云端统计' }}
  </button>
  <template v-if="stats">
    <p>云端统计更新于 {{ new Date(stats.updated).toLocaleString('zh-CN') }}</p>
    <strong>当日写作 {{ stats.todayWords }} / {{ stats.dailyGoal }} 字</strong>
    <progress :value="stats.todayWords" :max="Math.max(1, stats.dailyGoal)"></progress>
    <TrendSpark :days="stats.trend" />
    <HeatCalendar :days="stats.wordCalendar" />
  </template>
  <p v-else>暂无云端统计缓存</p>
</template>
<style scoped>
.sides > div {
  min-width: 0;
}
.sides button {
  width: 95%;
  text-align: left;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
progress {
  display: block;
  width: 100%;
  accent-color: var(--brand-base);
  margin: 10px 0;
}
</style>
