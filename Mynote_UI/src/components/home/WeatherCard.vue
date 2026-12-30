<script setup lang="ts">
/**
 * 天气卡片：纯展示组件，数据由父级（HomeView）传入，保持单向数据流。
 *
 * 产品设定：天气是"可忽略的失败"——取不到时只显示一句温和的占位，
 * 不用错误色、不弹提示，不打扰书写。
 */
import WeatherIcon from './WeatherIcon.vue'
import { computed } from 'vue'
import type { Weather } from '@/api/types'

const props = withDefaults(
  defineProps<{
    weather: Weather | null
    loading?: boolean
  }>(),
  { loading: false },
)

/** 从 "2026-10-04 08:30" 或 ISO 串里取 HH:mm */
function hhmm(s: string | undefined): string {
  if (!s) return ''
  const m = /(?:T| )(\d{2}:\d{2})/.exec(s)
  return m?.[1] ?? s
}

/** "2026-10-05" → "10月5日" */
function shortCn(iso: string | undefined): string {
  if (!iso) return ''
  const p = iso.split('-')
  const mo = Number(p[1])
  const d = Number(p[2])
  return Number.isFinite(mo) && Number.isFinite(d) && mo > 0 && d > 0 ? `${mo}月${d}日` : iso
}

const forecast = computed(() => (props.weather?.forecast ?? []).slice(0, 4))

function num(v: number | undefined): string {
  return typeof v === 'number' ? String(Math.round(v)) : '—'
}
</script>

<template>
  <section class="card wx">
    <div class="wx__head">
      <h3 class="wx__title">{{ props.weather?.city || '窗外' }} · 天气</h3>
      <span v-if="props.weather?.updatedAt" class="wx__time muted">{{ hhmm(props.weather.updatedAt) }} 更新</span>
    </div>

    <!-- 首次加载中：骨架 -->
    <div v-if="props.loading && !props.weather" class="wx__skeleton">
      <div class="skeleton" style="height: 54px; width: 70%"></div>
      <div class="skeleton" style="height: 14px; width: 45%; margin-top: var(--sp-3)"></div>
    </div>

    <!-- 取不到：温和占位，不给错误感 -->
    <div v-else-if="!props.weather" class="wx__empty">
      <svg class="wx__empty-icon" viewBox="0 0 24 24" fill="none" aria-hidden="true">
        <path
          d="M7 17h9.5a3.5 3.5 0 0 0 .4-6.97A5 5 0 0 0 7.6 8.2 3.9 3.9 0 0 0 7 17Z"
          stroke="currentColor"
          stroke-width="1.4"
          stroke-linecap="round"
          stroke-linejoin="round"
        />
      </svg>
      <span>天气没取到，待会儿再看</span>
    </div>

    <template v-else>
      <div class="wx__main">
        <WeatherIcon :icon="props.weather.icon" class="wx__icon" />
        <div>
          <p class="wx__temp metric">{{ num(props.weather.temperature) }}<span>°</span></p>
          <p class="wx__text">{{ props.weather.weatherText }}</p>
        </div>
      </div>
      <div class="wx__meta">
        <div><span>体感</span><strong>{{ num(props.weather.feelsLike) }}°</strong></div>
        <div><span>湿度</span><strong>{{ num(props.weather.humidity) }}%</strong></div>
        <div><span>风速</span><strong>{{ num(props.weather.windSpeed) }} km/h</strong></div>
      </div>

      <div v-if="forecast.length" class="wx__forecast">
        <div v-for="(f, i) in forecast" :key="f.date || i" class="wx__day">
          <span class="wx__day-date muted">{{ shortCn(f.date) }}</span>
          <WeatherIcon class="wx__symbol" :icon="f.icon" />
          <span class="wx__day-text">{{ f.text }}</span>
          <span class="wx__day-temp metric">{{ num(f.min) }}° / {{ num(f.max) }}°</span>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.wx {
  container-type: inline-size;
  display: flex;
  flex-direction: column;
  gap: var(--sp-4);
  min-width: 0;
}
.wx__head, .wx__main, .wx__empty {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-2);
}
.wx__title { font-size: 14px; overflow-wrap: anywhere; }
.wx__time { font-size: 12px; white-space: nowrap; }
.wx__main {
  flex: 1.25;
  min-height: 98px;
  justify-content: center;
  gap: var(--sp-5);
}
.wx__icon { width: clamp(64px, 28cqw, 98px); aspect-ratio: 1; object-fit: contain; }
.wx__temp { font-size: clamp(42px, 16cqw, 60px); font-weight: 600; line-height: 1; }
.wx__temp span { font-size: .68em; vertical-align: top; }
.wx__text { font-size: 15px; margin-top: 5px; color: var(--ink-2); }
.wx__meta, .wx__forecast {
  display: grid;
  grid-auto-flow: column;
  grid-auto-columns: 1fr;
  align-items: center;
  text-align: center;
}
.wx__meta {
  background: var(--brand-soft);
  border-radius: var(--r-md);
  padding: 12px 0;
  color: var(--ink-2);
  font-size: 12px;
}
.wx__meta div + div { border-left: 1px solid var(--brand-line); }
.wx__meta strong { display: block; margin-top: 4px; color: var(--ink); font-size: 14px; font-weight: 600; }
.wx__forecast { flex: 1; gap: 4px; }
.wx__day {
  display: grid;
  gap: 5px;
  justify-items: center;
  align-content: center;
  font-size: 12px;
}
.wx__symbol { width: 32px; height: 32px; object-fit: contain; }
.wx__day-text { color: var(--ink-2); }
.wx__day-temp { font-size: 13px; font-weight: 600; }
.wx__empty {
  flex: 1;
  min-height: 140px;
  justify-content: center;
  flex-direction: column;
  color: var(--ink-3);
  font-size: 13px;
}
.wx__empty-icon { width: 52px; height: 52px; color: var(--ink-4); }
@container (max-width: 270px) {
  .wx__forecast { grid-auto-flow: row; grid-template-columns: 1fr 1fr; row-gap: 14px; }
  .wx__meta strong { font-size: 12px; }
}
</style>
