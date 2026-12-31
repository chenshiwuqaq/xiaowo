import {invoke} from '@tauri-apps/api/core'
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import '../src/styles/tokens.css'
import 'element-plus/dist/index.css'
import '../src/styles/base.css'
import './workspace.css'
import './shell.css'
import { tooltip } from '../src/directives/tooltip'
import { createMemoryHistory, createRouter } from 'vue-router'
const router = createRouter({
  history: createMemoryHistory(),
  routes: [{ path: '/:pathMatch(.*)*', component: { render: () => null } }],
})
import { ElMessage } from 'element-plus'
import Workspace from './Workspace.vue'

document.addEventListener(
  'click',
  (e) => {
    const a = (e.target as Element)?.closest('a')
    if (!a) return
    if (a.hasAttribute('download') && a.protocol === 'blob:') return
    if (
      a.closest('.shared') &&
      a.origin === location.origin &&
      ['/market', '/settings', '/notes'].includes(a.pathname)
    ) {
      if (a.closest('.writer') || a.pathname === '/notes') {
        e.preventDefault()
        window.dispatchEvent(new CustomEvent('workspace-link', { detail: a.href }))
      }
      return
    }
    e.preventDefault()
    if (a.closest('.shared') && a.protocol === 'https:' && confirm('复制外部链接到剪贴板？\n' + a.href)) {
      void navigator.clipboard.writeText(a.href).then(
        () => ElMessage.success('链接已复制'),
        () => ElMessage.error('请手动复制链接'),
      )
    }
  },
  true,
)
createApp(Workspace)
  .provide('plugin-launch',(nonce:string)=>invoke('workspace',{op:'web',session:'',q:{page:'plugin',nonce}}))
  .provide('deviceThemeStorage', false)
  .use(createPinia())
  .use(router)
  .directive('tooltip', tooltip)
  .mount('#app')
