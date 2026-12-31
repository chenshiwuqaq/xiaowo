<script setup lang="ts">
import {onBeforeUnmount,ref,nextTick} from 'vue'
import {extensionApi,type Release} from '@/api/extensions'
import PluginPage from '@/components/market/PluginPage.vue'
import type {PickRequest} from './pluginRun'

const dialog=ref<HTMLDialogElement>()
const data=ref<{release:Release;page:string;pick:PickRequest}>()
let done:((ticket?:string)=>void)|undefined
function finish(ticket?:string){
  dialog.value?.close()
  data.value=undefined
  done?.(ticket)
  done=undefined
}
onBeforeUnmount(()=>finish())
async function choose(pick:PickRequest,valid:()=>boolean){
  const [,key,page]=pick.runtime.split(':')
  const release=(await extensionApi.list()).find(v=>v.id===Number(key)&&v.installed&&v.enabled)
  if(!page||!release||!release.manifest.platform?.entries.some(e=>e.page===page&&e.surface==='workflow'))
    throw Error('需要重新安装或启用来源插件')
  if(!valid())return
  data.value={release,page,pick}
  await nextTick()
  if(!dialog.value||!valid()){finish();return}
  dialog.value.showModal()
  return new Promise<string|undefined>(resolve=>done=resolve)
}
defineExpose({choose})
</script>
<template>
  <dialog ref="dialog" aria-label="工作流输入" @cancel.prevent="finish()">
    <PluginPage v-if="data" :release="data.release" :pages="[data.page]" :pick="data.pick" @close="finish()" @picked="finish" />
  </dialog>
</template>
<style scoped>
dialog{width:min(780px,96vw);max-height:90vh;overflow:auto;margin:auto;padding:0;border:none;color:var(--ink);background:var(--paper);border-radius:var(--r-lg)}
dialog::backdrop{background:rgba(41,31,22,.35)}
</style>
