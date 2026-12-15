<script setup>
import { ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { getAdminToken, setAdminToken } from '../api/request'

const router = useRouter()
const route = useRoute()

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

function saveToken() {
  setAdminToken(tokenDraft.value)
  tokenSaved.value = true
  setTimeout(() => { tokenSaved.value = false }, 1800)
}
</script>

<template>
  <div class="flex min-h-screen">
    <!-- Sidebar -->
    <aside class="w-52 shrink-0 flex flex-col border-r" style="background:rgba(255,255,255,0.7);border-color:rgba(248,165,182,0.3);backdrop-filter:blur(8px)">
      <div class="flex items-center gap-2 px-5 pt-6 pb-8">
        <div class="w-9 h-9 rounded-full bg-pink-200 flex items-center justify-center text-lg">🌸</div>
        <span class="text-lg font-medium text-pink-800">Yuni</span>
      </div>
      <nav class="flex-1 px-3 space-y-1">
        <router-link
          v-for="item in navItems"
          :key="item.path"
          :to="item.path"
          class="flex items-center gap-3 px-4 py-2.5 rounded-xl text-sm transition-all"
          :class="item.path === '/'
            ? route.path === '/'
              ? 'bg-pink-100 text-pink-700 font-medium shadow-sm'
              : 'text-pink-600 hover:bg-pink-50'
            : route.path.startsWith(item.path)
              ? 'bg-pink-100 text-pink-700 font-medium shadow-sm'
              : 'text-pink-600 hover:bg-pink-50'"
        >
          <span>{{ item.icon }}</span>
          <span>{{ item.label }}</span>
        </router-link>
      </nav>
      <div class="px-4 pb-4 space-y-2">
        <label class="block text-[11px] text-pink-400" for="admin-token">管理令牌（可选，保存在本机浏览器）</label>
        <div class="flex gap-1.5">
          <input
            id="admin-token"
            v-model="tokenDraft"
            type="password"
            autocomplete="off"
            placeholder="X-Admin-Token"
            class="min-w-0 flex-1 rounded-lg border border-pink-200 bg-white/80 px-2 py-1 text-xs outline-none focus:border-pink-400"
            @keyup.enter="saveToken"
          />
          <button class="rounded-lg bg-pink-100 px-2 py-1 text-xs text-pink-600 hover:bg-pink-200" type="button" @click="saveToken">保存</button>
        </div>
        <p class="text-[11px]" :class="tokenSaved ? 'text-green-600' : 'text-pink-300'">
          {{ tokenSaved ? '已保存，管理请求将自动携带' : '配置了 yuni.admin.token 时必须填写' }}
        </p>
      </div>
      <div class="px-5 pb-6">
        <div class="text-xs text-pink-300 flex items-center gap-1.5">
          <span class="w-1.5 h-1.5 rounded-full bg-green-400"></span>
          运行中
        </div>
      </div>
    </aside>

    <!-- Main Content -->
    <main class="flex-1 p-8 flex flex-col overflow-y-auto" style="height: 100vh;">
      <router-view />
    </main>
  </div>
</template>
