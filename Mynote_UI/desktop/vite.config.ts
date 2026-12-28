import { defineConfig, normalizePath } from 'vite'
import { resolve } from 'node:path'
import vue from '@vitejs/plugin-vue'
import { cpSync } from 'node:fs'
export default defineConfig({
  resolve: {
    alias: {
      '@/api/http': normalizePath(resolve('bridge.ts')),
      '@/stores/user': normalizePath(resolve('bridge.ts')),
      '@': resolve('../src'),
    },
  },
  plugins: [
    {
      name: 'desktop-api',
      enforce: 'pre',
      resolveId(id, importer) {
        if (
          id === '@/api/http' ||
          id === '@/stores/user' ||
          (id === './http' && importer?.replaceAll('\\', '/').includes('/src/api/'))
        )
          return normalizePath(resolve('bridge.ts'))
      },
    },
    vue(),
    {
      name: 'local-vditor',
      generateBundle() {
        const modules = [...this.getModuleIds()]
        if (modules.filter((id) => normalizePath(id).endsWith('/desktop/bridge.ts')).length !== 1)
          this.error('桌面账号桥接必须是单实例')
        for (const id of modules) {
          if (/\/src\/(api\/http|stores\/user)\.ts$/.test(id.replaceAll('\\', '/')))
            this.error('桌面构建禁止引入网页令牌管理')
        }
      },
      closeBundle() {
        cpSync('../node_modules/vditor/dist', 'dist/vditor/dist', { recursive: true })
        cpSync('../public/font-licenses.txt', 'dist/font-licenses.txt')
      },
    },
  ],
})
