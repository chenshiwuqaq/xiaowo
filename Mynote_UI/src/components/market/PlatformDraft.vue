<script setup lang="ts">
import {ref} from 'vue'
import {extensionApi,type ExtensionManifest} from '@/api/extensions'
import {disclosure,platform} from '@/api/platform'
import {ElMessage} from 'element-plus'
const emit=defineEmits<{saved:[]}>()
const file=ref<File>(),plan=ref<ExtensionManifest>(),busy=ref(false),issue=ref('')
async function check(e:Event){
  const input=e.target as HTMLInputElement
  file.value=input.files?.[0]
  input.value=''
  issue.value=''
  plan.value=undefined
  if(!file.value)return
  busy.value=true
  try{plan.value=await platform.inspect(file.value)}
  catch(e){issue.value=(e as Error).message}
  finally{busy.value=false}
}
async function save(){
  if(!file.value||!plan.value)return
  busy.value=true
  try{
    await extensionApi.upload(file.value)
    file.value=plan.value=undefined
    ElMessage.success('已保存私有版本，可先安装试用')
    emit('saved')
  }catch(e){issue.value=(e as Error).message}
  finally{busy.value=false}
}
</script>
<template>
  <section class="card draft">
    <h3>校验 V2 插件包</h3>
    <input type="file" accept=".zip" :disabled="busy" @change="check">
    <p v-if="issue" role="alert">{{issue}}</p>
    <template v-if="plan?.platform">
      <strong>{{plan.name}} · v{{plan.version}} · API {{plan.platform.minHostApi}}</strong>
      <p>{{plan.description}}</p><p style="white-space:pre-line">{{disclosure(plan)}}</p>
      <div v-for="(page,id) in plan.platform.pages" :key="id" class="preview">
        <h4>{{page.title}} · {{page.type}}</h4>
        <span v-if="page.type==='files'">选择文件 · {{page.accept.join(' / ')}}</span>
        <span v-else-if="page.type==='list'">{{page.label}} · {{page.subtitle}} → {{page.detail}}</span>
        <span v-else>{{page.tool}} → {{page.body}}</span>
      </div>
      <small>SHA-256 · {{plan.platform.digest}}</small>
      <button class="btn btn--primary" :disabled="busy" @click="save">保存私有版本</button>
    </template>
  </section>
</template>
<style scoped>.draft{padding:20px;display:grid;gap:12px;overflow-wrap:anywhere}.preview{background:var(--paper-muted);padding:14px;border-radius:var(--r-md)}</style>
