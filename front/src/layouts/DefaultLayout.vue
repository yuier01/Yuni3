<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getAdminToken, setAdminToken } from '../api/request'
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

const tokenDraft = ref(getAdminToken())
const tokenSaved = ref(false)
const authRequired = ref(false)
const tokenInput = ref(null)
let savedTimer = null
let reloadTimer = null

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

function saveToken() {
  const next = tokenDraft.value.trim()
  const changed = next !== getAdminToken()
  setAdminToken(next)
  tokenSaved.value = true
  authRequired.value = false
  clearTimeout(savedTimer)
  savedTimer = setTimeout(() => { tokenSaved.value = false }, 1800)
  // Every page fetches its own data on mount. Reloading is the only way to
  // guarantee views with failed requests also retry with the new token.
  if (changed) {
    clearTimeout(reloadTimer)
    reloadTimer = setTimeout(() => window.location.reload(), 350)
  }
}

function focusTokenInput() {
  tokenInput.value?.focus()
}

function onUnauthorized() {
  authRequired.value = true
  setAdminToken('')
  router.replace({ name: 'token-gate', query: { redirect: route.fullPath } })
}

onMounted(() => window.addEventListener('yuni:unauthorized', onUnauthorized))
onUnmounted(() => {
  window.removeEventListener('yuni:unauthorized', onUnauthorized)
  clearTimeout(savedTimer)
  clearTimeout(reloadTimer)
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

      <div class="space-y-2 px-3 pb-3 md:px-4 md:pb-4">
        <label class="block text-[11px] text-pink-700" for="admin-token">管理令牌（可选，仅保存在本机浏览器）</label>
        <div class="flex gap-1.5">
          <input
            id="admin-token"
            ref="tokenInput"
            v-model="tokenDraft"
            type="password"
            autocomplete="off"
            placeholder="X-Admin-Token"
            class="min-w-0 flex-1 rounded-lg border border-pink-300 bg-white/90 px-2 py-1.5 text-xs text-pink-900 placeholder-pink-400 focus:border-pink-500"
            @keyup.enter="saveToken"
          />
          <button class="rounded-lg bg-pink-100 px-2.5 py-1.5 text-xs font-medium text-pink-800 hover:bg-pink-200" type="button" @click="saveToken">保存</button>
        </div>
        <p class="text-[11px]" :class="tokenSaved ? 'text-emerald-700' : authRequired ? 'text-rose-700' : 'text-pink-600'" role="status">
          {{ tokenSaved ? '已保存，正在应用新令牌…' : authRequired ? '认证失败，请填写有效的管理令牌' : '仅后端配置了 yuni.admin.token 时需要填写' }}
        </p>
      </div>

      <div class="hidden px-5 pb-6 md:block">
        <div class="flex items-center gap-2 text-xs text-pink-700" role="status" :title="statusError || undefined">
          <span class="h-2 w-2 rounded-full" :class="statusDotClass"></span>
          {{ statusText }}
        </div>
      </div>
    </aside>

    <main class="flex min-w-0 flex-1 flex-col p-3 sm:p-5 lg:p-8 md:h-dvh md:overflow-y-auto">
      <div
        v-if="authRequired"
        class="mb-4 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-800"
        role="alert"
      >
        <span>管理接口认证失败，当前数据可能无法加载。请填写有效的管理令牌。</span>
        <button class="rounded-lg bg-white px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-100" type="button" @click="focusTokenInput">去填写令牌</button>
      </div>
      <router-view />
    </main>
  </div>
</template>
