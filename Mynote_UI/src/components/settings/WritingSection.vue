<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { aiPreferences, notifyPreferences } from '@/utils/aiPreferences'
import { useRouter } from 'vue-router'
import { getCode } from '@/api/http'
import EditorTypography from './EditorTypography.vue'
import { useThemeStore } from '@/stores/theme'
import { useUserStore } from '@/stores/user'
const userStore = useUserStore()
const router = useRouter()

type FeedbackKind = 'ok' | 'err' | 'info'
const feedback = ref<{ kind: FeedbackKind; text: string } | null>(null)
let feedbackTimer: ReturnType<typeof setTimeout> | undefined

function say(kind: FeedbackKind, text: string, holdMs = 5000) {
  if (feedbackTimer) clearTimeout(feedbackTimer)
  feedback.value = { kind, text }
  feedbackTimer = setTimeout(() => {
    feedback.value = null
  }, holdMs)
}

onBeforeUnmount(() => {
  if (feedbackTimer) clearTimeout(feedbackTimer)
})

function explain(error: unknown): string {
  const code = getCode(error)
  const raw = error instanceof Error && error.message ? error.message : ''
  if (code === 1005) return raw || '填写的值超出了允许范围'
  if (code === 400) return raw || '参数校验没有通过'
  return raw || '保存没有成功'
}

const weatherCity = ref('')
const dailyGoal = ref<number | string>(2000)
const theme = useThemeStore()
const saving = ref(false)
const companion = ref(aiPreferences())

function fillFromProfile() {
  const p = userStore.profile
  if (!p) return
  weatherCity.value = p.weatherCity ?? ''
  dailyGoal.value = typeof p.dailyGoal === 'number' ? p.dailyGoal : 2000
  companion.value = aiPreferences(p.aiFeatureMap)
}

watch(() => userStore.profile, fillFromProfile)

onMounted(() => {
  fillFromProfile()
  if (!userStore.profile) {
    userStore.fetchProfile().catch((error: unknown) => say('err', '资料加载失败：' + explain(error)))
  }
})

async function save() {
  const city = weatherCity.value.trim()
  const goal = Number(dailyGoal.value)
  if (!Number.isFinite(goal) || goal < 0 || goal > 20000) {
    say('err', '每日目标字数要在 0~20000 之间（0 表示不设目标）')
    return
  }
  if (city.length > 24) {
    say('err', '城市名不要太长（24 字以内）')
    return
  }
  saving.value = true
  try {
    await userStore.saveSettings({
      weatherCity: city,
      dailyGoal: Math.round(goal),
      fontSize: theme.fontSize,
      editorFont: theme.editorFont,
      aiToolbar: companion.value.toolbar,
      aiAutomatic: companion.value.automatic,
    })
    notifyPreferences()
    say('ok', '书写习惯已保存')
  } catch (error) {
    const code = getCode(error)
    const reason = code === 1005 ? '有数值超出了允许范围' : code === 400 ? '参数校验没有通过' : explain(error)
    say('err', `${reason}——界面上的字体与字号变化依然生效，但没有存进账号`, 6500)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <section class="card sec">
    <h2 class="sec__title">书写习惯</h2>

    <div v-if="feedback" class="fb" :class="`fb--${feedback.kind}`" role="status">{{ feedback.text }}</div>

    <div class="form-grid">
      <label class="field-row">
        <span class="field-row__label">天气城市</span>
        <input v-model="weatherCity" class="field" maxlength="24" placeholder="例如：杭州" />
      </label>

      <label class="field-row">
        <span class="field-row__label">每日目标字数</span>
        <input v-model.number="dailyGoal" class="field" type="number" min="0" max="20000" step="100" placeholder="0 表示不设目标" />
        <span class="field-row__hint muted">0 ~ 20000。</span>
      </label>

      <EditorTypography />

      <div class="field-row">
        <span class="field-row__label">AI 伴写</span>
        <label class="feature-check"><input v-model="companion.toolbar" type="checkbox" />悬停或选中文字时显示快捷栏</label>
        <span class="field-row__hint muted">桌面端按 Alt + / 也可以打开快捷栏。</span>
      </div>

      <div class="field-row">
        <label class="feature-check" data-guide="companion">
          <input v-model="companion.automatic" type="checkbox" />
          <strong>自动联想 · 猜你想写</strong>
        </label>
        <span class="field-row__hint muted">桌面端停笔后，光标旁会出现浅色建议。按 Tab 采纳，按 Esc 或继续输入即可忽略。未采纳的文字不会保存。</span>
        <span class="field-row__hint muted">默认关闭。开启后，标题和光标附近的草稿会发送给所选模型服务商，可能产生费用。每个账号每分钟最多请求 6 次。</span>
        <RouterLink class="field-row__hint" to="/settings?section=ai">设置联想使用的 AI 模型 →</RouterLink>
      </div>

      <div class="field-row">
        <span class="field-row__label">笔记类型与插件</span>
        <div class="plugin-actions">
          <RouterLink class="btn btn--sm" to="/settings?section=types">按类型选择插件</RouterLink>
          <button class="btn btn--sm" type="button" @click="router.push('/market?panel=developer')">管理我的插件</button>
          <button class="btn btn--sm" type="button" @click="router.push('/market?panel=connections')">服务连接</button>
        </div>
      </div>
    </div>

    <div class="sec__foot">
      <button type="button" class="btn btn--primary" :disabled="saving" @click="save">
        {{ saving ? '保存中…' : '保存设置' }}
      </button>
    </div>
  </section>
</template>

<style scoped>
.sec__title {
  font-size: 17px;
}

.sec__desc {
  margin-top: 2px;
  font-size: 13px;
}

.fb {
  margin-top: var(--sp-4);
  padding: 9px 12px;
  border-radius: var(--r-md);
  border: 1px solid transparent;
  font-size: 13px;
  line-height: 1.6;
}

.fb--ok {
  background: color-mix(in srgb, var(--ok) 12%, var(--paper-surface));
  border-color: color-mix(in srgb, var(--ok) 38%, transparent);
  color: color-mix(in srgb, var(--ok) 70%, var(--ink));
}

.fb--err {
  background: color-mix(in srgb, var(--danger) 10%, var(--paper-surface));
  border-color: color-mix(in srgb, var(--danger) 36%, transparent);
  color: color-mix(in srgb, var(--danger) 72%, var(--ink));
}

.fb--info {
  background: var(--brand-soft);
  border-color: var(--brand-line);
  color: var(--brand-text);
}

.form-grid {
  display: grid;
  gap: var(--sp-4);
  margin-top: var(--sp-4);
  max-width: 480px;
}

.field-row {
  display: grid;
  gap: 6px;
}

.field-row__label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-2);
}

.field-row__hint {
  font-size: 12px;
  line-height: 1.6;
}

.feature-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--ink-2);
  cursor: pointer;
}

.feature-check input {
  accent-color: var(--brand-base);
}

.plugin-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sp-2);
}

.sec__foot {
  margin-top: var(--sp-5);
  display: flex;
  justify-content: flex-end;
}
</style>
