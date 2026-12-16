import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig({
  plugins: [vue(), tailwindcss()],
  test: {
    environment: 'jsdom',
    clearMocks: true,
    // Playwright specs live under tests/e2e and must not be collected by Vitest.
    include: ['src/**/*.test.js'],
  },
  server: {
    watch: {
      // Windows editors write atomically through short-lived `.*.tmpdir` folders.
      // Node 26 can report EBUSY when Vite tries to watch those files before they
      // disappear, which crashes the dev server. None of these are app sources.
      ignored: [
        '**/.git/**',
        '**/node_modules/**',
        '**/dist/**',
        '**/test-results/**',
        '**/playwright-report/**',
        '**/.*.tmpdir/**',
        '**/.*.tmp*',
      ],
    },
    proxy: {
      '/admin': {
        target: 'http://localhost:11451',
        changeOrigin: true,
      },
      '/ws': {
        target: 'http://localhost:11451',
        ws: true,
        changeOrigin: true,
      },
    },
  },
})
