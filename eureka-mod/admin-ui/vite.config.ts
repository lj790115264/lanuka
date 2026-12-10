import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// Build output goes straight into the server jar's static resources:
// the admin console is then served by the Eureka server itself at /admin/.
export default defineConfig({
  plugins: [vue()],
  base: '/admin/',
  build: {
    outDir: '../server/src/main/resources/static/admin',
    emptyOutDir: true,
  },
  server: {
    port: 5173,
    proxy: {
      // Defaults to the real server on 8761; override when running a dev backend
      // elsewhere, e.g. DEV_API_TARGET=http://localhost:8799 npm run dev
      '/admin/api': process.env.DEV_API_TARGET || 'http://localhost:8761',
    },
  },
})
