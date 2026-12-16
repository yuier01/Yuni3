<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { getDashboardStats, getSystemInfo } from '../api/dashboard'
import { useBotStatus } from '../composables/useBotStatus'

const dashboardStats = ref(null)
const systemInfo = ref(null)
const statsLoading = ref(false)
const systemLoading = ref(false)
const statsError = ref('')
const systemError = ref('')
const lastUpdated = ref(null)
let timer = null
let mounted = true

const { botStatus, statusLoading, statusError, refreshBotStatus } = useBotStatus(30000)

const stats = [
  { icon: '🐧', key: 'group_count', label: '接入群组' },
  { icon: '💬', key: 'today_message_count', label: '今日收/发消息' },
  { icon: '👥', key: 'today_active_group_count', label: '今日活跃群' },
  { icon: '⏱', key: 'uptime', label: '运行时长' },
]

function statValue(key) {
  const value = dashboardStats.value?.[key]
  return value === null || value === undefined || value === '' ? '--' : value
}

function parseBytes(value) {
  if (typeof value === 'number') return Number.isFinite(value) ? value : 0
  if (!value) return 0
  const match = String(value).trim().match(/^([\d.]+)\s*([KMGT]?)i?B?$/i)
  if (!match) return 0
  const num = Number(match[1])
  const exponent = { '': 0, K: 1, M: 2, G: 3, T: 4 }[match[2].toUpperCase()] ?? 0
  return Number.isFinite(num) ? num * 1024 ** exponent : 0
}

function percent(used, total) {
  const u = parseBytes(used)
  const t = parseBytes(total)
  return t > 0 ? Math.min(100, Math.max(0, (u / t) * 100)) : 0
}

const memoryPercent = computed(() => percent(systemInfo.value?.used_ram, systemInfo.value?.total_ram_max))
const diskPercent = computed(() => percent(systemInfo.value?.disk_used, systemInfo.value?.disk_total))
const lastUpdatedText = computed(() => lastUpdated.value
  ? lastUpdated.value.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit' })
  : '--')
const hasError = computed(() => !!(statsError.value || systemError.value || statusError.value))

async function loadStats(showLoading = false) {
  if (showLoading) statsLoading.value = true
  try {
    dashboardStats.value = await getDashboardStats()
    statsError.value = ''
  } catch (e) {
    statsError.value = e.message || '加载统计数据失败'
  } finally {
    statsLoading.value = false
  }
}

async function loadSystem(showLoading = false) {
  if (showLoading) systemLoading.value = true
  try {
    systemInfo.value = await getSystemInfo()
    systemError.value = ''
  } catch (e) {
    systemError.value = e.message || '加载系统资源失败'
  } finally {
    systemLoading.value = false
  }
}

async function loadAll(showLoading = false) {
  await Promise.allSettled([loadStats(showLoading), loadSystem(showLoading), refreshBotStatus(true)])
  if (mounted) lastUpdated.value = new Date()
}

onMounted(() => {
  loadAll(true)
  timer = setInterval(() => loadAll(false), 30000)
})

onUnmounted(() => {
  mounted = false
  clearInterval(timer)
})
</script>

<template>
  <div class="space-y-6">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div>
        <h2 class="text-xl font-bold text-pink-900 lg:text-2xl">🌸 今日概览</h2>
        <p class="mt-1 text-xs text-pink-600">每 30 秒自动更新 · 最近更新 {{ lastUpdatedText }}</p>
      </div>
      <button
        type="button"
        class="rounded-lg border border-pink-200 bg-white/80 px-3 py-2 text-sm font-medium text-pink-800 hover:bg-pink-50 disabled:opacity-60"
        :disabled="statsLoading || systemLoading || statusLoading"
        @click="loadAll(true)"
      >{{ statsLoading || systemLoading ? '刷新中…' : '刷新数据' }}</button>
    </div>

    <div v-if="hasError" class="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-800" role="alert">
      <span>部分数据加载失败：{{ statsError || systemError || statusError }}</span>
      <button type="button" class="rounded-lg bg-white px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-100" @click="loadAll(true)">重试</button>
    </div>

    <!-- 统计卡片 -->
    <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4" :class="{ 'animate-pulse': statsLoading && !dashboardStats }">
      <div v-for="s in stats" :key="s.key" class="yuni-card">
        <div class="mb-2 text-2xl" aria-hidden="true">{{ s.icon }}</div>
        <div class="text-2xl font-bold text-pink-800">{{ statValue(s.key) }}</div>
        <div class="mt-1 text-sm text-pink-700">{{ s.label }}</div>
      </div>
    </div>

    <div class="grid grid-cols-1 gap-4 xl:grid-cols-2">
      <!-- Bot 状态 -->
      <section class="yuni-card" aria-labelledby="bot-status-title">
        <div class="mb-4 flex items-center justify-between gap-3">
          <h3 id="bot-status-title" class="text-sm font-semibold tracking-wide text-pink-800 lg:text-base">🤖 Bot 状态</h3>
          <span class="text-xs text-pink-600">{{ statusLoading ? '检查中…' : '每 30 秒检查' }}</span>
        </div>
        <div class="space-y-3 text-sm lg:text-base">
          <div class="flex items-center justify-between gap-4">
            <span class="text-pink-700">连接状态</span>
            <span class="flex items-center gap-1.5 font-medium text-pink-900">
              <span class="h-2 w-2 rounded-full" :class="botStatus?.online ? 'bg-emerald-500' : 'bg-slate-400'"></span>
              {{ statusError ? '状态不可用' : (botStatus?.status_text || '--') }}
            </span>
          </div>
          <div class="flex justify-between gap-4">
            <span class="text-pink-700">QQ</span>
            <span class="font-mono text-pink-900">{{ botStatus?.bot_id || '--' }}</span>
          </div>
          <div class="flex justify-between gap-4">
            <span class="text-pink-700">昵称</span>
            <span class="text-pink-900">{{ botStatus?.nickname || '--' }}</span>
          </div>
          <div class="flex justify-between gap-4">
            <span class="text-pink-700">协议</span>
            <span class="text-pink-900">{{ botStatus?.protocol || '--' }}</span>
          </div>
        </div>
      </section>

      <!-- 系统资源 -->
      <section class="yuni-card" aria-labelledby="system-resource-title">
        <div class="mb-4 flex items-center justify-between gap-3">
          <h3 id="system-resource-title" class="text-sm font-semibold tracking-wide text-pink-800 lg:text-base">📊 系统资源</h3>
          <span class="text-xs text-pink-600">{{ systemLoading ? '读取中…' : '宿主机视角' }}</span>
        </div>
        <div class="space-y-3 text-sm lg:text-base">
          <div>
            <div class="mb-1 flex justify-between gap-3">
              <span class="text-pink-700">物理内存</span>
              <span class="text-pink-900">{{ systemInfo?.used_ram || '--' }} / {{ systemInfo?.total_ram_max || '--' }}</span>
            </div>
            <div class="h-2 overflow-hidden rounded-full bg-pink-100" role="progressbar" aria-label="物理内存使用率" aria-valuemin="0" aria-valuemax="100" :aria-valuenow="Math.round(memoryPercent)">
              <div class="h-full rounded-full bg-gradient-to-r from-pink-400 to-pink-600" :style="{ width: memoryPercent + '%' }"></div>
            </div>
          </div>
          <div>
            <div class="mb-1 flex justify-between gap-3">
              <span class="text-pink-700">磁盘 (data/)</span>
              <span class="text-pink-900">{{ systemInfo?.disk_used || '--' }} / {{ systemInfo?.disk_total || '--' }}</span>
            </div>
            <div class="h-2 overflow-hidden rounded-full bg-pink-100" role="progressbar" aria-label="磁盘使用率" aria-valuemin="0" aria-valuemax="100" :aria-valuenow="Math.round(diskPercent)">
              <div class="h-full rounded-full bg-gradient-to-r from-pink-400 to-pink-600" :style="{ width: diskPercent + '%' }"></div>
            </div>
          </div>
          <div class="flex justify-between gap-4">
            <span class="text-pink-700">CPU</span>
            <span class="text-pink-900">{{ systemInfo?.cpu_usage || '--' }}</span>
          </div>
          <div class="flex justify-between gap-4">
            <span class="text-pink-700">数据库</span>
            <span class="text-pink-900">{{ systemInfo?.db_info || '--' }}</span>
          </div>
        </div>
      </section>
    </div>

    <!-- 关于 Yuni -->
    <section class="yuni-card relative overflow-hidden" aria-labelledby="about-title">
      <div
        class="absolute inset-0 opacity-10"
        style="background:
          radial-gradient(ellipse at 10% 30%, #f8bbd0 0%, transparent 60%),
          radial-gradient(ellipse at 90% 70%, #f48fb1 0%, transparent 50%);"
        aria-hidden="true"
      ></div>
      <div class="relative">
        <h3 id="about-title" class="mb-4 text-sm font-semibold tracking-wide text-pink-800 lg:text-base">🌸 关于 Yuni</h3>
        <p class="mb-5 text-sm leading-relaxed text-pink-900 lg:text-base">
          Yuni 是一个基于 Spring Boot 的跨平台 QQ 聊天机器人框架，支持插件热加载与卸载，拥有命令解析与事件分发系统。
        </p>
        <div class="grid grid-cols-1 gap-3 text-sm sm:grid-cols-2 lg:text-base">
          <a href="https://github.com/yuier01/Yuni3" target="_blank" rel="noreferrer" class="flex items-center gap-2 rounded-xl bg-pink-50/80 px-3 py-2 text-pink-800 transition-colors hover:bg-pink-100">
            <span class="text-lg" aria-hidden="true">📦</span><span>Yuni3 后端</span>
          </a>
          <a href="https://github.com/yuier01/Yuni3-plugin-repo" target="_blank" rel="noreferrer" class="flex items-center gap-2 rounded-xl bg-pink-50/80 px-3 py-2 text-pink-800 transition-colors hover:bg-pink-100">
            <span class="text-lg" aria-hidden="true">🧩</span><span>插件仓库</span>
          </a>
          <a href="https://github.com/yuier01/Yuni-front" target="_blank" rel="noreferrer" class="flex items-center gap-2 rounded-xl bg-pink-50/80 px-3 py-2 text-pink-800 transition-colors hover:bg-pink-100">
            <span class="text-lg" aria-hidden="true">🎨</span><span>Yuni 前端</span>
          </a>
          <a href="https://yuni.yuier.com" target="_blank" rel="noreferrer" class="flex items-center gap-2 rounded-xl bg-pink-50/80 px-3 py-2 text-pink-800 transition-colors hover:bg-pink-100">
            <span class="text-lg" aria-hidden="true">📖</span><span>使用文档</span>
          </a>
        </div>
      </div>
    </section>
  </div>
</template>
