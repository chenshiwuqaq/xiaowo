<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch, onBeforeUnmount } from 'vue'
import {
  User,
  Lock,
  Medal,
  Brush,
  EditPen,
  MagicStick,
  Files,
  Monitor,
  Reading,
  ArrowRight,
} from '@element-plus/icons-vue'
import { account, mediaUrl } from './bridge'
import { aiApi } from '../src/api'
import ProfileSection from '../src/components/settings/ProfileSection.vue'
import PasswordSection from '../src/components/settings/PasswordSection.vue'
import GrowthSection from '../src/components/settings/GrowthSection.vue'
import AppearanceSection from '../src/components/settings/AppearanceSection.vue'
import WritingSection from '../src/components/settings/WritingSection.vue'
const Models = defineAsyncComponent(() => import('../src/components/settings/AiModelSection.vue'))
const props = defineProps<{ active: boolean; name: string; cloud: boolean }>()
const section = defineModel<string>('section', { required: true })
const emit = defineEmits<{ connect: []; guide: []; refresh: [configured: boolean]; restore: [] }>()
const tabs = [
  { id: 'profile', title: '个人资料', icon: User },
  { id: 'growth', title: '成长与头衔', icon: Medal },
  { id: 'password', title: '账号安全', icon: Lock },
  { id: 'appearance', title: '外观偏好', icon: Brush },
  { id: 'writing', title: '书写与伴写', icon: EditPen },
  { id: 'ai', title: 'AI 模型', icon: MagicStick },
  { id: 'types', title: '笔记类型', icon: Files },
  { id: 'device', title: '本机与同步', icon: Monitor },
]
const nickname = computed(() => account.profile?.username || props.name)
const issue = ref(''),
  loading = ref(false)
async function reload() {
  loading.value = true
  issue.value = ''
  try {
    await account.fetchProfile()
  } catch (e) {
    issue.value = String(e)
  } finally {
    loading.value = false
  }
}
function refreshModels() {
  if (props.active)
    void aiApi
      .status()
      .then((a) => emit('refresh', a.configured))
      .catch(() => {})
}
watch(
  () => props.active,
  (a) => {
    if (a && !account.profile) void reload()
  },
  { immediate: true },
)
watch(
  section,
  (tab, previous) => {
    if (previous === 'ai') refreshModels()
    if (previous === 'appearance' || previous === 'writing') emit('restore')
    if (tab === 'growth' && props.active) void account.refreshGrowth()
  },
  { immediate: true },
)
onBeforeUnmount(() => {
  if (section.value === 'ai') refreshModels()
  emit('restore')
})
</script>
<template>
  <div class="settings">
    <nav class="options" aria-label="设置分类">
      <h1>设置</h1>
      <div class="identity">
        <img
          v-if="mediaUrl(account.profile?.avatar || '')"
          :src="mediaUrl(account.profile?.avatar || '')"
          alt=""
        />
        <b v-else>{{ nickname.slice(0, 1) }}</b>
        <div>
          <strong>{{ nickname }}</strong
          ><small>{{ account.profile?.account || (cloud ? '小窝账号' : '本机笔记') }}</small>
        </div>
      </div>
      <button
        v-for="tab in tabs"
        :key="tab.id"
        :aria-current="section === tab.id ? 'page' : undefined"
        @click="section = tab.id"
      >
        <component :is="tab.icon" />{{ tab.title }}<ArrowRight v-if="section === tab.id" />
      </button>
      <button class="guide" @click="emit('guide')"><Reading />入门引导</button>
    </nav>
    <div class="content" :key="section">
      <slot v-if="section === 'device'" name="device" />
      <section class="card connect-card" v-else-if="!active">
        <Monitor />
        <h2>{{ tabs.find((t) => t.id === section)?.title }}</h2>
        <p>
          {{ cloud ? '恢复连接后即可查看并更新账号设置。' : '登录小窝账号后，即可管理个人资料和云端偏好。' }}
        </p>
        <button class="btn btn--primary" @click="emit('connect')">
          {{ cloud ? '恢复连接' : '切换账号' }}
        </button>
      </section>
      <section v-else-if="loading || issue" class="card connect-card">
        <p>{{ issue || '正在读取资料…' }}</p>
        <button v-if="issue" class="btn" @click="reload">重新加载</button>
      </section>
      <template v-else>
        <PasswordSection v-if="section === 'password'" />
        <AppearanceSection v-else-if="section === 'appearance'" />
        <GrowthSection v-else-if="section === 'growth'" />
        <WritingSection v-else-if="section === 'writing'" />
        <Models v-else-if="section === 'ai'" />
        <section class="card connect-card" v-else-if="section === 'types'">
          <Files />
          <h2>笔记类型</h2>
          <slot name="types" />
        </section>
        <ProfileSection v-else :resolve-image="mediaUrl" />
        <button
          v-if="['profile', 'appearance', 'writing'].includes(section)"
          class="btn btn--ghost reload"
          @click="reload"
        >
          重新加载账号资料
        </button>
      </template>
    </div>
  </div>
</template>
<style scoped>
.settings {
  margin: auto;
  max-width: 1190px;
  height: 100%;
  display: grid;
  grid-template-columns: clamp(190px, 19vw, 238px) minmax(0, 1fr);
  gap: clamp(20px, 3vw, 44px);
  padding: 0 clamp(18px, 3.5vw, 50px);
}
.options,
.content {
  padding: clamp(20px, 4vh, 44px) 5px;
  overflow: auto;
  scrollbar-width: thin;
}
.options h1 {
  font-size: 27px;
  margin: 0 0 18px 10px;
}
.identity,
.options button {
  display: flex;
  align-items: center;
  gap: 13px;
}
.identity {
  margin: 0 0 22px;
  padding: 15px 11px;
  border-radius: var(--r-lg);
  background: linear-gradient(120deg, var(--brand-soft), var(--paper-surface));
}
.identity b,
.identity img {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  object-fit: cover;
  border-radius: 50%;
  background: var(--brand-base);
  color: white;
  font-size: 18px;
  flex: none;
}
.identity div {
  min-width: 0;
}
.identity small,
.identity strong {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.identity small {
  color: var(--ink-3);
}
.options button {
  background: transparent;
  border: 0;
  text-align: left;
  cursor: pointer;
  padding: 12px 15px;
  border-radius: 12px;
  color: var(--ink-2);
  font-size: 15px;
  width: 100%;
  margin: 2px 0;
}
.options button[aria-current],
.options button:hover {
  background: var(--brand-soft);
  color: var(--brand-text);
}
.options button[aria-current] {
  font-weight: 600;
}
.options button.guide {
  margin-top: 18px;
  color: var(--ink-3);
}
.options svg {
  width: 19px;
  height: 19px;
}
.options svg + svg {
  margin-left: auto;
  width: 13px;
}
.content :deep(.card) {
  padding: clamp(22px, 3vw, 38px);
}
.reload {
  margin-top: 14px;
}
@media (max-height: 720px) {
  .options button {
    padding-block: 8px;
  }
  .identity {
    margin-bottom: 8px;
  }
  .options button.guide {
    margin-top: 8px;
  }
}
</style>
