<script setup lang="ts">
import { Plus, Clock, Star, Document, ArrowRight, EditPen, Medal, Refresh } from '@element-plus/icons-vue'
import { account } from './bridge'
import WeatherCard from '../src/components/home/WeatherCard.vue'
import { watch, computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { DesktopRepository, Status } from './repository'
import type { HomeOverview } from '../src/api/types'
import HeatCalendar from '../src/components/home/HeatCalendar.vue'
import TrendSpark from '../src/components/home/TrendSpark.vue'

type Card = { id: number; uid: string; title: string; modified: number }
type Stats = Pick<HomeOverview, 'todayWords' | 'dailyGoal' | 'weather' | 'trend' | 'wordCalendar'> & {
  noteCount?: number
  streakDays?: number
  updated: number
}
type HomeData = { recent: Card[]; pinned: Card[]; stats: Stats | null; estimate: number }
const props = defineProps<{ repo: DesktopRepository; status: Status; busy: boolean }>()
const emit = defineEmits<{ open: [note: Card]; create: []; notes: []; equip: [rank: number]; checkin: [] }>()
const data = ref<HomeData>()
const stats = computed(() => data.value?.stats)
const growth = computed(() => (account.growth?.ranks?.length ? account.growth : null))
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
watch([online, () => props.busy], ([active, busy]) => {
  if (active && !busy && (!data.value?.stats || Date.now() - data.value.stats.updated > 60000)) void refresh()
})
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
  <div class="home">
    <section class="landscape">
      <svg viewBox="0 0 570 226" preserveAspectRatio="xMaxYMax meet" aria-hidden="true">
        <circle cx="386" cy="76" r="61" fill="#ffe5ac" opacity=".52" />
        <circle cx="386" cy="76" r="40" fill="#ffbd73" />
        <path
          d="M155 71h92q-10-15-29-9-19-32-40 1-12-2-23 8M432 44h107q-8-12-26-11-10-26-30-7-17-10-27 10-20-2-24 8"
          fill="#fff9eb"
        />
        <path d="M0 204Q84 171 157 158T298 116Q376 92 437 120T570 92V226H0" fill="#e7ba94" />
        <path d="M0 213Q70 200 132 176T283 162Q348 168 467 113T570 90V226H0" fill="#9eae90" />
        <path d="M0 226Q129 166 241 184T450 150L570 113V226" fill="#748f79" />
        <g fill="#415d54">
          <path d="M485 162l31-111 34 111M519 177l35-102 35 102M221 186l20-91 22 91M200 190l19-72 13 72" />
        </g>
        <path d="M297 126h97v67h-97z" fill="#ffedc9" />
        <path d="M394 126h72v64h-72z" fill="#edba89" />
        <path d="M430 108V72h13v41" fill="#944d39" />
        <path d="M280 130l49-52h100l48 52z" fill="#b75d40" />
        <path d="M295 130l45-46 43 46v62h-88z" fill="#fff2d3" />
        <path
          d="M286 132l54-55 51 55"
          fill="none"
          stroke="#8c4737"
          stroke-width="8"
          stroke-linejoin="round"
        />
        <path d="M326 189v-35a13 13 0 0 1 26 0v35M407 145h15v20h-15zM435 145h15v20h-15z" fill="#655445" />
        <circle cx="340" cy="118" r="8" fill="#d98454" />
        <path d="M0 226Q188 185 257 186T470 167Q535 147 570 173V226" fill="#b8bf85" />
        <path d="M325 186Q455 200 319 226H220q191-34 105-40" fill="#ffe1b0" />
        <path d="M381 226Q479 182 570 193V226M0 226q103-31 211 0" fill="#658271" />
        <path
          d="M262 48q7-1 12 6 5-7 13-8m-4-13q6-1 10 5 4-6 11-6"
          fill="none"
          stroke="#7f675a"
          stroke-linecap="round"
          stroke-width="2.5"
        />
      </svg>
      <div class="welcome-copy">
        <span>{{
          now.toLocaleString('zh-CN', {
            month: 'long',
            day: 'numeric',
            weekday: 'long',
            hour: '2-digit',
            minute: '2-digit',
          })
        }}</span>
        <h1>
          {{ greeting }}，{{
            account.profile?.username || status.name || (repo.account === 1 ? '小禾' : '小满')
          }}
        </h1>
        <button class="btn btn--primary" @click="emit('create')"><Plus />新建笔记</button>
      </div>
    </section>
    <div class="lists" v-if="data">
      <section
        class="card quick"
        v-for="(title, key) in { recent: '最近在写', pinned: '置顶笔记' }"
        :key="key"
      >
        <header>
          <component :is="key === 'recent' ? Clock : Star" />
          <h2>{{ title }}</h2>
          <button v-if="key === 'recent'" @click="emit('notes')">全部笔记<ArrowRight /></button>
        </header>
        <button class="row" v-for="n in data[key]" :key="n.uid" @click="emit('open', n)">
          <Document /><span>{{ n.title || '未命名笔记' }}</span>
          <time>{{
            new Date(n.modified).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' })
          }}</time>
        </button>
        <div v-if="!data[key].length" class="blank">
          <component :is="key === 'recent' ? Document : Star" />{{
            key === 'recent' ? '写下第一篇笔记，随时继续' : '置顶常用笔记，方便下次打开'
          }}
        </div>
      </section>
    </div>
    <div class="insights">
      <div class="card summary">
        <header>
          <EditPen />
          <h2>写作概览</h2>
          <button v-if="online" :disabled="busy || loading" @click="refresh">
            <Refresh />{{ loading ? '更新中' : '刷新' }}
          </button>
        </header>
        <div class="totals">
          <div>
            <strong>{{ stats?.noteCount ?? status.downloaded }}</strong
            >{{ stats?.noteCount != null ? '云端笔记' : '本机笔记' }}
          </div>
          <div>
            <strong>{{ stats?.todayWords ?? data?.estimate ?? '—' }}</strong
            >{{ stats ? '今日写作' : '待提交字数估算' }}
          </div>
          <div>
            <strong>{{ stats?.streakDays ?? status.pending }}</strong
            >{{ stats?.streakDays != null ? '连续写作天数' : '待同步笔记' }}
          </div>
        </div>
        <template v-if="stats">
          <div class="goal">
            <span>今日目标 · {{ stats.dailyGoal }} 字</span
            ><span>{{ new Date(stats.updated).toLocaleString('zh-CN') }} 更新</span>
          </div>
          <progress :value="stats.todayWords" :max="Math.max(1, stats.dailyGoal)" />
        </template>
        <p v-if="stats && (data?.estimate || status.held)">
          本机待提交约 {{ data?.estimate || 0 }} 字 · {{ status.held || 0 }} 份待核算
        </p>
        <p v-if="error" role="status">{{ error }} · 本机笔记仍可打开</p>
      </div>
      <section class="card rank" v-if="growth">
        <header>
          <Medal />
          <h2>
            Lv.{{ growth.level }} · {{ growth.customTitle || growth.ranks[growth.equipped - 1]?.title }}
          </h2>
        </header>
        <progress
          v-if="growth.ranks[growth.level]"
          :max="growth.ranks[growth.level]!.threshold"
          :value="growth.xp"
        />
        <p>{{ growth.xp }} XP　·　连续签到 {{ growth.streak }} 天</p>
        <select
          class="field"
          aria-label="佩戴头衔"
          :value="growth.automatic ? 0 : growth.equipped"
          :disabled="busy || loading || !online"
          @change="emit('equip', Number(($event.target as HTMLSelectElement).value))"
        >
          <option :value="0">自动佩戴</option>
          <option v-for="(r, i) in growth.ranks.slice(0, growth.level)" :key="i" :value="i + 1">
            {{ r.title }}
          </option>
        </select>
        <button
          class="btn"
          :disabled="busy || loading || !online || growth.checkedIn"
          @click="emit('checkin')"
        >
          {{ growth.checkedIn ? '已签到' : '在线签到' }}
        </button>
      </section>
      <WeatherCard v-if="stats?.weather" :weather="stats.weather" />
    </div>
    <TrendSpark v-if="stats?.trend.length" :days="stats.trend" />
    <HeatCalendar v-if="stats?.wordCalendar.length" :days="stats.wordCalendar" />
  </div>
</template>
<style scoped>
.home {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 22px;
  max-width: 1260px;
  padding: clamp(22px, 3vw, 46px);
  margin: auto;
}
.landscape {
  position: relative;
  isolation: isolate;
  overflow: hidden;
  background: linear-gradient(105deg, var(--brand-soft), color-mix(in srgb, #f9e1c6 65%, var(--paper-page)));
  border-radius: calc(var(--r-lg) + 6px);
}
.landscape > svg {
  position: absolute;
  right: 0;
  bottom: 0;
  height: 100%;
  width: min(61%, 530px);
  z-index: -1;
  mask-image: linear-gradient(to right, transparent, #000 23%);
}
.welcome-copy {
  padding: 31px 4%;
  width: 58%;
  color: var(--brand-text);
}
.welcome-copy h1 {
  color: var(--ink);
  margin: 7px 0 21px;
  font-size: clamp(24px, 2.5vw, 35px);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.welcome-copy button {
  padding: 11px 20px;
  gap: 9px;
}
.lists,
.insights {
  display: grid;
  gap: 22px;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr);
}
.insights {
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
}
.home .card {
  min-width: 0;
  padding: 20px 24px;
}
header,
.row,
header button {
  display: flex;
  align-items: center;
  gap: 10px;
}
header {
  margin-bottom: 13px;
}
header svg,
.row svg,
.btn svg {
  width: 19px;
  height: 19px;
  color: var(--brand-text);
  flex: none;
}
.btn svg {
  color: inherit;
}
h2 {
  font-size: 17px;
  margin: 0;
}
header button,
.row {
  border: 0;
  cursor: pointer;
  background: none;
}
header button {
  margin-left: auto;
  color: var(--ink-3);
  font-size: 13px;
  gap: 4px;
}
header button svg {
  width: 14px;
}
.row {
  padding: 11px 7px;
  border-radius: 10px;
  width: 100%;
  color: var(--ink);
  text-align: left;
}
.row:hover,
header button:hover {
  background: var(--brand-soft);
  color: var(--brand-text);
}
.row svg {
  width: 31px;
  height: 31px;
  padding: 6px;
  border-radius: 8px;
  background: var(--brand-soft);
}
.row span {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
time {
  margin-left: auto;
  font-size: 13px;
  color: var(--ink-3);
}
.blank {
  min-height: 145px;
  display: grid;
  justify-items: center;
  align-content: center;
  gap: 12px;
  color: var(--ink-3);
}
.blank svg {
  width: 40px;
  color: var(--brand-line);
}
.totals,
.goal {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  font-size: 13px;
  color: var(--ink-3);
  flex-wrap: wrap;
}
.totals {
  margin: 20px 0;
}
.totals strong {
  display: block;
  color: var(--ink);
  font-size: 25px;
  font-weight: 600;
}
.rank p {
  margin: 20px 0;
}
.rank select {
  width: auto;
  margin-right: 10px;
}
progress {
  width: 100%;
  height: 10px;
  accent-color: var(--brand-base);
}
@media (max-width: 980px) {
  .home,
  .lists,
  .insights {
    gap: 16px;
  }
  .home .card {
    padding: 16px;
  }
  .landscape > svg {
    width: 58%;
  }
}
</style>
