<script setup lang="ts">
import {onMounted,ref,computed,watch} from 'vue'
import {usePluginWindows} from '../market/pluginWindows'
import {pluginPages} from './pluginPages'
import {extensionApi,type Release} from '@/api/extensions'
import PluginPage from '@/components/market/PluginPage.vue'
const props=defineProps<{noteId:number|null;selection:string;multiple:boolean;pending:boolean}>()
const emit=defineEmits<{insert:[text:string]}>()
const all=ref<Release[]>([]),opened=ref<Release>(),issue=ref('')
const windows=usePluginWindows()
const pages=(r:Release)=>pluginPages(r,props,!!windows)
function toggle(r:Release){
  if(!windows){opened.value=r;return}
  const item=windows.find(r.id)
  if(item&&!item.collapsed)return windows.close(r.id)
  windows.open(r,props.pending?undefined:props)
}
const available=computed(()=>all.value.filter(r=>pages(r).length))
watch(()=>[props.noteId,props.multiple,props.pending,props.selection],()=>opened.value=undefined)
watch(()=>props.multiple,()=>windows?.leaveContext())
onMounted(async()=>{
  try{all.value=(await extensionApi.list()).filter(r=>r.enabled&&r.installed&&r.manifest.platform)}
  catch(e){issue.value=(e as Error).message}
})
</script>
<template>
  <p v-if="issue" role="alert">{{issue}}</p>
  <PluginPage v-if="opened" :release="opened" :pages="pages(opened)" :editor="!multiple" @close="opened=undefined" @insert="text=>{opened=undefined;emit('insert',text)}"/>
  <div v-else-if="available.length" class="entries">
    <strong v-if="windows">插件浮窗</strong>
    <button v-for="r in available" class="btn btn--sm" :key="r.id"
      :class="{'btn--primary':windows?.find(r.id)}"
      :disabled="pending && !(windows && (windows.find(r.id) || pluginPages(r).length))" @click="toggle(r)">
      {{r.manifest.name}}
      <span v-if="windows">{{windows.find(r.id)?(windows.find(r.id)?.collapsed?'展开':'关闭'):'打开'}}</span>
    </button>
  </div>
</template>
<style scoped>.entries{display:flex;flex-wrap:wrap;gap:8px}.entries strong{width:100%}.entries span{opacity:.8}</style>
