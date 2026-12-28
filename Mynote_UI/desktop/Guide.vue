<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { account } from './bridge'
import { userApi } from '../src/api'
import type { DesktopRepository } from './repository'
const props = defineProps<{ repo: DesktopRepository; replay: boolean }>()
const emit = defineEmits<{ done: [] }>()
const steps = [
  ['欢迎来到小窝', '在「设置」管理这台电脑上的字体、图片和备份。登录后可以单独同步账号偏好。'],
  ['选择笔记类型', '在「分类管理」建立类型、标签和目录。断网时仍可选择已下载的分类。'],
  ['为类型配插件', '从「插件」安装工具，在分类管理中绑定到类型。选中文字后打开在线工具，确认参数再运行。'],
  ['让助手接着写', '在设置中配置模型。自动联想默认关闭，允许后按 Tab 接受灰字，Esc 忽略。'],
  ['调整书写外观', '在「账号资料与同步偏好」选择主色、纸张和字号。可以只应用到本机。'],
  ['开始写作', '按 Ctrl + N 新建，Ctrl + S 保存到本机。联网后查看每篇笔记的同步状态。'],
]
const linked = props.repo.account === 3 && !props.replay && !!account.profile?.guideStep
const step = ref(linked ? account.profile!.guideStep : 1)
const busy = ref(false),
  issue = ref('')
onMounted(async () => {
  if (props.replay || props.repo.account === 3) return
  try {
    const previous = await props.repo.call<number>('deskCache', { name: 'guide' })
    if (previous >= 1 && previous <= steps.length) step.value = previous
  } catch (e) {
    issue.value = String(e)
  }
})
async function move(target: number) {
  if (busy.value) return
  busy.value = true
  issue.value = ''
  try {
    if (linked) {
      target = await userApi.moveGuide(target)
      if (account.profile) account.profile.guideStep = target
    } else if (!props.replay && props.repo.account !== 3)
      await props.repo.call('deskCache', { name: 'guide', data: target })
    if (target === 0) emit('done')
    else step.value = target
  } catch (e) {
    issue.value = String(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <small>小窝入门 · {{ step }} / {{ steps.length }}　{{ linked ? '同步账号进度' : '本机回看' }}</small>
  <h2>{{ steps[step - 1]?.[0] }}</h2>
  <p>{{ steps[step - 1]?.[1] }}</p>
  <p role="alert" v-if="issue">{{ issue }}</p>
  <button :disabled="busy || step <= 1" @click="move(step - 1)">上一步</button>
  <button :disabled="busy" class="primary" @click="move(step === steps.length ? 0 : step + 1)">
    {{ step === steps.length ? '完成' : '下一步' }}
  </button>
  <button :disabled="busy" @click="move(0)">跳过</button>
</template>
