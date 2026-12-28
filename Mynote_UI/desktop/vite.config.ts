import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { cpSync } from 'node:fs'
export default defineConfig({
  plugins: [
    vue(),
    {
      name: 'local-vditor',
      closeBundle() {
        cpSync('../node_modules/vditor/dist', 'dist/vditor/dist', { recursive: true })
        cpSync('../public/font-licenses.txt', 'dist/font-licenses.txt')
      },
    },
  ],
})
