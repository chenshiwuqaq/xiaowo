import { createApp } from 'vue'
import '../src/styles/tokens.css'
import './workspace.css'
import Workspace from './Workspace.vue'

document.addEventListener(
  'click',
  (e) => {
    if ((e.target as Element)?.closest('a')) e.preventDefault()
  },
  true,
)
createApp(Workspace).mount('#app')
