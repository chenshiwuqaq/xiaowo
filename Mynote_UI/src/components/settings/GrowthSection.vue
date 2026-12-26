<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useUserStore } from '@/stores/user'
import { userApi } from '@/api'
import TitleBadge from '@/components/TitleBadge.vue'

const user = useUserStore()
const g = computed(() => user.growth)
const busy = ref(false)
const error = ref('')
const feedback = ref('')
const draft = ref('')
watch(() => g.value?.customTitle, title => { draft.value = title ?? '' }, { immediate: true })

async function equip(rank: number, title?: string) {
  if (busy.value) return
  error.value = ''
  feedback.value = ''
  busy.value = true
  try {
    user.applyGrowth(await userApi.equip(rank, title))
    feedback.value = rank ? `已佩戴「${user.equippedTitle}」` : '升级后将自动佩戴新头衔'
  } catch (e) {
    error.value = e instanceof Error ? e.message : '头衔保存失败，请重试'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section v-if="g" class="card collection">
    <div class="row">
      <h2>成长与头衔</h2>
      <strong>Lv.{{ g.level }} · {{ g.xp.toLocaleString() }} 经验</strong>
    </div>
    <div class="row">
      <span>已解锁 {{ g.level }} / {{ g.ranks.length }} · 点击已解锁的头衔即可固定佩戴</span>
      <button class="btn btn--sm" :disabled="busy || g.automatic" type="button" @click="equip(0)">
        {{ g.automatic ? '✓ 自动跟随等级' : '恢复自动佩戴' }}
      </button>
    </div>
    <div class="ranks">
      <button v-for="(rank, i) in g.ranks" :key="rank.threshold" type="button"
        :aria-pressed="i + 1 === g.equipped" :disabled="busy || i >= g.level" @click="equip(i + 1)">
        <span class="row">
          <b>Lv.{{ i + 1 }}</b>
          <span v-if="i + 1 === g.equipped" class="wearing">✓ 佩戴中</span>
          <span v-else>{{ rank.threshold }} 经验</span>
        </span>
        <TitleBadge :tier="i + 1" :label="i + 1 === g.ranks.length && g.customTitle ? g.customTitle : rank.title"
          :class="{ long: i + 1 === g.ranks.length && (g.customTitle?.length ?? 0) > 5 }" />
        <span v-if="i >= g.level" class="locked">
          <svg width="12" height="12" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true">
            <rect x="3" y="7" width="10" height="8" rx="2" /><path d="M5 7V5a3 3 0 0 1 6 0v2" />
          </svg>
          还差 {{ rank.threshold - g.xp }}
        </span>
        <span v-else>{{ i + 1 === g.equipped ? (g.automatic ? '跟随等级' : '已固定') : '点击佩戴' }}</span>
      </button>
    </div>

    <form v-if="g.level === g.ranks.length" @submit.prevent="equip(g.level, draft.trim())">
      <label for="title-input">自定义头衔 · 1–8 个字，可含数字、空格和间隔号</label>
      <div class="row">
        <input id="title-input" class="field" v-model="draft" :placeholder="g.ranks.at(-1)?.title" />
        <button class="btn btn--primary" :disabled="busy || !draft.trim()">保存并佩戴</button>
      </div>
    </form>
    <p v-else>达到 Lv.10 后，可以为自己写一个专属头衔。</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="feedback" class="wearing" role="status">{{ feedback }}</p>
    <div class="rules">
      <h3>如何获得经验</h3>
      <p>每天在小窝主页签到，首日得 {{ g.rewards[0] }} 点，连续签到逐日增加，第 {{ g.rewards.length }} 天起每天得 {{ g.rewards.at(-1) }} 点。漏签后从首日重新计算。</p>
      <p>保存笔记时，正文每累计新增 {{ g.wordsPerXp }} 字得 1 点，每天最多 {{ g.dailyLimit }} 点。导入文件和恢复历史版本不计入。删改不会扣除经验。</p>
      <p>每天按北京时间零点重置。历史字数仅用于统计。</p>
    </div>
  </section>
  <p v-else-if="user.growthError" role="alert">{{ user.growthError }}
    <button class="btn btn--sm" @click="user.refreshGrowth">重新加载</button>
  </p>
  <p v-else>正在加载成长记录…</p>
</template>

<style scoped>
.collection { display: grid; gap: 16px; font-size: 13px; color: var(--ink-2); }
h2 { font-size: 17px; color: var(--ink); }
h3 { font-size: 14px; margin-bottom: 6px; }
.row { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 6px; }
.ranks { display: grid; grid-template-columns: repeat(auto-fit, minmax(128px, 1fr)); gap: 10px; }
.ranks button {
  display: grid; grid-template-columns: minmax(0, 1fr); place-items: center; gap: 10px; padding: 10px 9px;
  background: var(--paper-raised); border: 1px solid var(--paper-line); border-radius: var(--r-md);
  font-size: 12px; color: var(--ink-2); cursor: pointer; transition: border-color .2s;
}
.ranks .long { max-width: 100%; font-size: 11px; padding-inline: 3px; white-space: normal; overflow-wrap: anywhere; }
.ranks .long :deep(svg) { display: none; }
.ranks button .row { width: 100%; }
.ranks button:disabled { cursor: default; background: transparent; }
.ranks button[aria-pressed=true], .ranks button:enabled:hover { background: var(--brand-soft); border-color: var(--brand-base); }
.wearing, strong { color: var(--brand-text); font-weight: 600; }
.locked { display: inline-flex; align-items: center; gap: 4px; }
form .row { margin-top: 6px; }
input { flex: 1; min-width: 160px; }
.error { color: var(--danger); }
.rules { padding-top: 16px; border-top: 1px solid var(--paper-line); }
.rules p + p { margin-top: 5px; }
@media (max-width: 520px) {
  .collection { padding: 14px; }
  .ranks { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 6px; }
  .ranks button { padding: 8px 4px; }
  .ranks :deep(.badge) { padding-inline: 5px; font-size: 11px; }
}
</style>
