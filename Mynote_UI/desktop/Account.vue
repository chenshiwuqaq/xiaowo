<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { account, settings, sameProfile, setProfile } from './bridge'
import { userApi, fileApi } from '../src/api'
import type { UserProfile } from '../src/api/types'
import type { Preferences } from './repository'
import { EDITOR_FONTS } from '../src/utils/editorFonts'
import { aiPreferences } from '../src/utils/aiPreferences'
const emit = defineEmits<{ apply: [prefs: Preferences] }>()
const busy = ref(false),
  notice = ref(''),
  base = ref<UserProfile>(),
  prefs = ref<ReturnType<typeof settings>>()
const name = ref(''),
  intro = ref(''),
  email = ref(''),
  file = ref<File>(),
  oldPass = ref(''),
  nextPass = ref('')
const changedAutomatic = ref(false)
const automatic = ref(false),
  toolbar = ref(true)
async function act(task: () => Promise<void>) {
  if (busy.value) return
  busy.value = true
  notice.value = ''
  try {
    await task()
  } catch (e) {
    notice.value = String(e)
  } finally {
    busy.value = false
  }
}
async function load() {
  const p = (base.value = await account.fetchProfile())
  name.value = p.username
  intro.value = p.intro || ''
  email.value = p.email || ''
  prefs.value = settings(p)
  const ai = aiPreferences(account.profile?.aiFeatureMap)
  changedAutomatic.value = false
  automatic.value = ai.automatic
  toolbar.value = ai.toolbar
  file.value = undefined
}
async function fresh() {
  if (!base.value || !sameProfile(base.value, await userApi.profile()))
    throw Error('网页资料已变化。当前输入已保留，请核对后重新加载。')
}
async function profile() {
  await fresh()
  const avatar = file.value ? (await fileApi.upload(file.value, 'avatar')).url : undefined
  await account.saveProfile(base.value!, {
    username: name.value,
    email: email.value,
    intro: intro.value,
    avatar,
  })
  await load()
  notice.value = '资料已更新'
}
function apply() {
  if (!prefs.value) return
  const { themeColor, themeMode, noteBg, editorFont, fontSize } = prefs.value
  emit('apply', {
    brand: themeColor,
    dark: themeMode === 'dark',
    background: noteBg,
    font: editorFont,
    size: fontSize,
  })
}
async function save() {
  if (
    automatic.value &&
    !confirm(
      '本次登录期间停笔时会自动发送本篇标题、类型与光标附近文字，调用模型可能计费。同步开启网页自动联想？',
    )
  )
    return
  await fresh()
  const p = await account.saveSettings({
    ...prefs.value,
    aiAutomatic: changedAutomatic.value ? automatic.value : undefined,
    aiToolbar: toolbar.value,
  })
  setProfile(p, automatic.value)
  base.value = p
  prefs.value = settings(p)
  apply()
  notice.value = '已保存账号偏好，并应用到本机'
}
async function password() {
  try {
    await userApi.changePassword({ oldPassword: oldPass.value, newPassword: nextPass.value })
    notice.value = '密码已更新'
  } finally {
    oldPass.value = nextPass.value = ''
  }
}
onMounted(() => act(load))
</script>
<template>
  <h2>账号资料与同步偏好</h2>
  <button :disabled="busy" @click="act(load)">重新加载网页资料</button>
  <p role="status">{{ notice }}</p>
  <fieldset v-if="base && prefs" :disabled="busy">
    <legend>{{ base.account }}</legend>
    <form @submit.prevent="act(profile)">
      <label>昵称<input v-model.trim="name" required maxlength="40" /></label>
      <label>邮箱<input v-model.trim="email" required type="email" /></label>
      <label>简介<textarea rows="2" maxlength="255" v-model="intro" /></label>
      <label
        >更换头像<input
          type="file"
          accept="image/png,image/jpeg,image/webp"
          @change="file = ($event.target as HTMLInputElement).files?.[0]"
      /></label>
      <button class="primary">保存资料</button>
    </form>
    <hr />
    <form @submit.prevent="act(save)">
      <label>主色<input type="color" v-model="prefs.themeColor" /></label>
      <select aria-label="明暗" v-model="prefs.themeMode">
        <option value="light">浅色</option>
        <option value="dark">深色</option>
      </select>
      <select aria-label="纸张" v-model="prefs.noteBg">
        <option
          v-for="(v, k) in {
            paper: '米纸',
            grid: '方格',
            dot: '点阵',
            ruled: '横线',
            star: '星点',
            cloud: '云朵',
          }"
          :value="k"
        >
          {{ v }}
        </option>
      </select>
      <select aria-label="字体" v-model="prefs.editorFont">
        <option v-for="f in EDITOR_FONTS" :value="f.key">{{ f.name }}</option>
      </select>
      <label>字号<input type="number" min="12" max="24" v-model.number="prefs.fontSize" required /></label>
      <label>城市<input v-model.trim="prefs.weatherCity" maxlength="50" required /></label>
      <label
        >每日目标<input type="number" min="0" max="20000" v-model.number="prefs.dailyGoal" required
      /></label>
      <label><input type="checkbox" v-model="toolbar" />选区快捷栏</label>
      <label
        ><input type="checkbox" v-model="automatic" @change="changedAutomatic = true" />自动联想 ·
        本机每次登录需重新允许</label
      >
      <p>保存会同步账号设置。图片下载和自动上传许可仅保存在这台设备。</p>
      <button type="button" @click="apply">只应用外观到本机</button>
      <button class="primary">同步偏好</button>
    </form>
    <hr />
    <form @submit.prevent="act(password)">
      <label
        >原密码<input required autocomplete="current-password" type="password" v-model="oldPass"
      /></label>
      <label>新密码<input required autocomplete="new-password" type="password" v-model="nextPass" /></label>
      <button>修改密码</button>
    </form>
  </fieldset>
</template>
<style scoped>
fieldset {
  border: 0;
  padding: 0;
}
form {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
input {
  border-bottom: 1px solid var(--brand-line);
  padding: 6px;
}
label {
  gap: 10px;
}
</style>
