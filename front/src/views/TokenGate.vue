<script setup>
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getAdminToken, setAdminToken, verifyAdminToken } from '../api/request'

const route = useRoute()
const router = useRouter()
const token = ref('')
const error = ref('')
const submitting = ref(false)
const showToken = ref(false)
const input = ref(null)

function targetPath() {
  const value = route.query.redirect
  return typeof value === 'string' && value.startsWith('/') && !value.startsWith('//') ? value : '/'
}

async function submit() {
  const value = token.value.trim()
  if (!value) {
    error.value = '请输入管理令牌'
    input.value?.focus()
    return
  }
  submitting.value = true
  error.value = ''
  const oldToken = getAdminToken()
  try {
    await verifyAdminToken(value)
    setAdminToken(value)
    await router.replace(targetPath())
  } catch (e) {
    setAdminToken(oldToken && oldToken !== value ? oldToken : '')
    error.value = e.status === 401
      ? '管理令牌无效，请重新输入'
      : (e.message || '暂时无法验证管理令牌，请稍后重试')
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  const saved = getAdminToken()
  if (!saved) {
    input.value?.focus()
    return
  }
  token.value = saved
  submitting.value = true
  try {
    await verifyAdminToken(saved)
    await router.replace(targetPath())
  } catch (e) {
    setAdminToken('')
    error.value = e.status === 401 ? '已保存的管理令牌已失效，请重新输入' : (e.message || '暂时无法验证管理令牌')
  } finally {
    submitting.value = false
    if (error.value) input.value?.focus()
  }
})
</script>

<template>
  <main class="flex min-h-dvh items-center justify-center bg-gradient-to-br from-pink-50 via-rose-50 to-amber-50 p-4">
    <section class="w-full max-w-md rounded-3xl border border-pink-200 bg-white/90 p-6 shadow-xl backdrop-blur sm:p-8" aria-labelledby="gate-title">
      <div class="mb-6 flex items-center gap-3">
        <div class="flex h-12 w-12 items-center justify-center rounded-2xl bg-pink-100 text-2xl" aria-hidden="true">🌸</div>
        <div>
          <h1 id="gate-title" class="text-xl font-bold text-pink-900">Yuni 管理控制台</h1>
          <p class="text-xs text-pink-500">受保护的管理入口</p>
        </div>
      </div>

      <h2 class="text-lg font-semibold text-pink-900">输入管理令牌</h2>
      <p class="mt-1 text-sm leading-6 text-pink-600">
        管理面板和所有 <code class="rounded bg-pink-50 px-1">/admin</code> 接口都需要验证。请先输入管理令牌，验证成功后才会进入面板。
      </p>

      <form class="mt-5 space-y-4" @submit.prevent="submit">
        <label class="block text-sm font-medium text-pink-800" for="gate-token">管理令牌</label>
        <div class="relative">
          <input
            id="gate-token"
            ref="input"
            v-model="token"
            :type="showToken ? 'text' : 'password'"
            autocomplete="current-password"
            :disabled="submitting"
            placeholder="输入 YUNI_ADMIN_TOKEN 的值"
            class="w-full rounded-xl border border-pink-300 bg-white px-3 py-2.5 pr-16 text-sm text-pink-950 outline-none placeholder:text-pink-300 focus:border-pink-500 focus:ring-2 focus:ring-pink-100 disabled:opacity-60"
            :aria-invalid="error ? 'true' : 'false'"
            aria-describedby="gate-error"
          />
          <button
            type="button"
            class="absolute right-2 top-1/2 -translate-y-1/2 rounded-lg px-2 py-1 text-xs text-pink-600 hover:bg-pink-50"
            @click="showToken = !showToken"
          >{{ showToken ? '隐藏' : '显示' }}</button>
        </div>
        <p v-if="error" id="gate-error" role="alert" class="rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-sm text-rose-700">
          {{ error }}
        </p>
        <button
          type="submit"
          class="w-full rounded-xl bg-pink-600 px-4 py-2.5 text-sm font-semibold text-white transition-colors hover:bg-pink-700 disabled:cursor-not-allowed disabled:opacity-60"
          :disabled="submitting"
        >{{ submitting ? '正在验证…' : '验证并进入管理面板' }}</button>
      </form>

      <div class="mt-5 rounded-xl bg-pink-50 p-3 text-xs leading-5 text-pink-600">
        <p><strong class="text-pink-800">管理令牌不是机器人令牌。</strong></p>
        <p class="mt-1">管理令牌用于进入本面板，对应部署环境中的 <code>YUNI_ADMIN_TOKEN</code>。它不会用于连接 OneBot，也不会写入适配器配置。</p>
        <p class="mt-1">令牌只保存在当前浏览器。清除浏览器存储或更换设备后需要重新输入。</p>
      </div>
    </section>
  </main>
</template>
