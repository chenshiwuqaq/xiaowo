<script setup lang="ts">
import { ref } from 'vue'
import type { Credentials } from './repository'
defineProps<{ busy: boolean; verify?: boolean }>()
const emit = defineEmits<{ submit: [credentials: Credentials] }>()
const username = ref(''),
  password = ref('')
function submit() {
  if (!username.value.trim() || !password.value) return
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
    <label
      >登录密码<input
        v-model="password"
        maxlength="128"
        type="password"
        autocomplete="off"
        required
        placeholder="请输入密码"
    /></label>
    <button class="primary" :disabled="busy || !username.trim() || !password">
      {{ busy ? '正在连接…' : verify ? '验证原账号' : '登录并下载笔记' }}
    </button>
    <small>HTTPS · 47.121.202.205　只在当前 Windows 用户下保留登录</small>
  </form>
</template>
