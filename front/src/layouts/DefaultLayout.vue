<script setup>
import { computed, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { setAdminToken } from '../api/request'
import { useBotStatus } from '../composables/useBotStatus'

const route = useRoute()
const router = useRouter()

const navItems = [
  { path: '/', label: '首页', icon: '🌸' },
  { path: '/groups', label: '群组管理', icon: '🐧' },
  { path: '/adapters', label: '适配器管理', icon: '🔌' },
  { path: '/plugins', label: '插件管理', icon: '🧩' },
  { path: '/database', label: '数据库', icon: '📊' },
  { path: '/settings', label: '系统设置', icon: '⚙' },
]

const { botStatus, statusLoading, statusError } = useBotStatus(15000)

const statusText = computed(() => {
  if (statusError.value) return 'Bot 状态不可用'
  if (botStatus.value?.online) return 'Bot 在线'
  if (statusLoading.value && !botStatus.value) return '状态检查中'
  if (botStatus.value) return 'Bot 离线'
  return '状态未知'
})

const statusDotClass = computed(() => {
  if (statusError.value) return 'bg-rose-400'
  if (botStatus.value?.online) return 'bg-emerald-500'
  if (statusLoading.value && !botStatus.value) return 'bg-amber-400'
  return 'bg-slate-400'
})

function isActive(item) {
  return item.path === '/' ? route.path === '/' : route.path.startsWith(item.path)
}

function onUnauthorized() {
  setAdminToken('')
  router.replace({ name: 'token-gate', query: { redirect: route.fullPath } })
}

onMounted(() => window.addEventListener('yuni:unauthorized', onUnauthorized))
onUnmounted(() => {
  window.removeEventListener('yuni:unauthorized', onUnauthorized)
})
</script>

<template>
  <div class="min-h-dvh md:flex">
    <aside class="flex w-full shrink-0 flex-col border-b border-pink-200/60 bg-white/70 backdrop-blur md:sticky md:top-0 md:h-dvh md:w-56 md:border-b-0 md:border-r">
      <div class="flex items-center justify-between gap-3 px-4 pb-3 pt-4 md:px-5 md:pb-7 md:pt-6">
        <div class="flex items-center gap-2">
          <div class="flex h-9 w-9 items-center justify-center rounded-full bg-pink-200 text-lg" aria-hidden="true">🌸</div>
          <div>
            <span class="text-lg font-semibold text-pink-800">Yuni</span>
            <span class="block text-[11px] text-pink-600">管理控制台</span>
          </div>
        </div>
        <div class="flex items-center gap-1.5 text-xs text-pink-700 md:hidden" role="status">
          <span class="h-2 w-2 rounded-full" :class="statusDotClass"></span>
          {{ statusText }}
        </div>
      </div>

      <nav class="flex gap-1 overflow-x-auto px-3 pb-2 md:min-h-0 md:flex-1 md:flex-col md:space-y-1 md:overflow-visible md:pb-0" aria-label="管理面板导航">
        <router-link
          v-for="item in navItems"
          :key="item.path"
          :to="item.path"
          class="flex shrink-0 items-center gap-2 whitespace-nowrap rounded-xl px-3 py-2.5 text-sm transition-colors md:gap-3 md:px-4"
          :class="isActive(item)
            ? 'bg-pink-100 font-medium text-pink-800 shadow-sm'
            : 'text-pink-700 hover:bg-pink-50'"
          :aria-current="isActive(item) ? 'page' : undefined"
        >
          <span aria-hidden="true">{{ item.icon }}</span>
          <span>{{ item.label }}</span>
        </router-link>
      </nav>

      <div class="hidden px-5 pb-6 md:block">
        <div class="flex items-center gap-2 text-xs text-pink-700" role="status" :title="statusError || undefined">
          <span class="h-2 w-2 rounded-full" :class="statusDotClass"></span>
          {{ statusText }}
        </div>
      </div>
    </aside>

    <main class="flex min-w-0 flex-1 flex-col p-3 sm:p-5 lg:p-8 md:h-dvh md:overflow-y-auto">
      <router-view />
    </main>
  </div>
</template>
