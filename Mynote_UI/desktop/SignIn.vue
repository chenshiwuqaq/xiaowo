<script setup lang="ts">
import { ref } from 'vue'
import type { Credentials } from './repository'
defineProps<{ busy: boolean }>()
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
    <label>栖迟账号<input v-model.trim="username" autocomplete="username" required /></label>
    <label
      >登录密码<input v-model="password" type="password" autocomplete="current-password" required
    /></label>
    <button class="primary" :disabled="busy">重新验证</button>
  </form>
</template>
