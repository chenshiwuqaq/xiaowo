<script setup lang="ts">
import { ref } from 'vue'
import type { Credentials } from './repository'
import { invoke } from '@tauri-apps/api/core'
const mode = ref('login'),
  nickname = ref(''),
  email = ref(''),
  posting = ref(false),
  result = ref('')
defineProps<{ busy: boolean; verify?: boolean }>()
const emit = defineEmits<{ submit: [credentials: Credentials] }>()
const username = ref(''),
  password = ref('')
function changeMode(id: string) {
  mode.value = id
  password.value = result.value = ''
}
async function submit() {
  if (!username.value.trim() || !password.value) return
  if (mode.value !== 'login') {
    posting.value = true
    result.value = ''
    try {
      const register = mode.value === 'register'
      await invoke('workspace', {
        op: mode.value,
        session: '',
        q: {
          account: username.value.trim(),
          email: email.value.trim(),
          ...(register
            ? { username: nickname.value.trim(), password: password.value }
            : { newPassword: password.value }),
        },
      })
      mode.value = 'login'
      result.value = register ? '注册成功，请登录' : '已修改密码，请重新登录'
    } catch (e) {
      result.value = String(e)
    } finally {
      password.value = ''
      posting.value = false
    }
    return
  }
  emit('submit', { username: username.value.trim(), password: password.value })
  password.value = ''
}
</script>
<template>
  <form class="signin" @submit.prevent="submit">
    <label
      >小窝账号<input
        v-model="username"
        maxlength="40"
        autocomplete="username"
        spellcheck="false"
        required
        placeholder="与网页端相同的账号"
    /></label>
    <label v-if="mode === 'register'">昵称<input v-model.trim="nickname" maxlength="40" required /></label>
    <label v-if="mode !== 'login'">账号邮箱<input v-model.trim="email" type="email" required /></label>
    <label
      >{{ mode === 'login' ? '登录密码' : '新密码'
      }}<input
        v-model="password"
        maxlength="128"
        type="password"
        autocomplete="off"
        required
        placeholder="请输入密码"
    /></label>
    <button class="primary" :disabled="posting || busy || !username.trim() || !password">
      {{
        posting
          ? '正在提交…'
          : mode === 'register'
            ? '注册账号'
            : mode === 'reset-password'
              ? '重置密码'
              : busy
                ? '正在连接…'
                : verify
                  ? '验证原账号'
                  : '登录并下载笔记'
      }}
    </button>
    <div v-if="!verify">
      <button
        type="button"
        v-for="(label, id) in { login: '返回登录', register: '注册', 'reset-password': '找回密码' }"
        v-show="mode !== id"
        :disabled="posting"
        @click="changeMode(id)"
      >
        {{ label }}
      </button>
    </div>
    <span role="status">{{ result }}</span>
    <small>HTTPS · 47.121.202.205　只在当前 Windows 用户下保留登录</small>
  </form>
</template>
