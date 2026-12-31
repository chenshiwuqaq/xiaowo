<script setup lang="ts">
import {onMounted,ref,computed,watch} from 'vue'
import {extensionApi,type Release} from '@/api/extensions'
import PluginPage from '@/components/market/PluginPage.vue'
const props=defineProps<{noteId:number|null;selection:string;multiple:boolean;pending:boolean}>()
const emit=defineEmits<{insert:[text:string]}>()
const all=ref<Release[]>([]),opened=ref<Release>(),issue=ref('')
const pages=(r:Release)=>Array.from(new Set(r.manifest.platform!.entries.filter(e=>
  props.multiple?e.context==='multiple':props.noteId&&(
    e.context==='note'||e.context==='selection'&&props.selection.trim()
  )).map(e=>e.page)))
const available=computed(()=>all.value.filter(r=>pages(r).length))
watch(()=>[props.noteId,props.multiple,props.pending,props.selection],()=>opened.value=undefined)
onMounted(async()=>{
  try{all.value=(await extensionApi.list()).filter(r=>r.enabled&&r.installed&&r.manifest.platform)}
  catch(e){issue.value=(e as Error).message}
})
</script>
<template>
  <p v-if="issue" role="alert">{{issue}}</p>
  <PluginPage v-if="opened" :release="opened" :pages="pages(opened)" :editor="!multiple" @close="opened=undefined" @insert="text=>{opened=undefined;emit('insert',text)}"/>
  <div v-else-if="available.length" class="entries">
    <button v-for="r in available" class="btn btn--sm" :key="r.id" :disabled="pending" @click="opened=r">{{r.manifest.name}}</button>
  </div>
</template>
<style scoped>.entries{display:flex;flex-wrap:wrap;gap:8px}</style>
