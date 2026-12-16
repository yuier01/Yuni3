<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { getPluginList, enablePlugin, disablePlugin, reloadPlugin } from '../../api/plugin'
import PluginDetailModal from '../../components/PluginDetailModal.vue'
import { groupPluginsByArtifact, pluginHint, pluginStateClass, pluginStateLabel } from '../../utils/plugins'

const plugins = ref([])
const loading = ref(false)
const refreshing = ref(false)
const error = ref('')
const expandedModules = ref({})
const searchQuery = ref('')
const togglingIds = ref(new Set())
const reloadingModules = ref(new Set())
const toast = ref(null)
let toastTimer = null

const modules = computed(() => groupPluginsByArtifact(plugins.value))

const filteredModules = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  if (!q) return modules.value
  return modules.value
    .map(mod => ({
      ...mod,
      plugins: mod.plugins.filter(p =>
        p.name?.toLowerCase().includes(q) ||
        p.full_id?.toLowerCase().includes(q) ||
        p.description?.toLowerCase().includes(q) ||
        mod.module_name?.toLowerCase().includes(q)
      ),
    }))
    .filter(mod => mod.plugins.length > 0)
})

const totalPlugins = computed(() =>
  filteredModules.value.reduce((sum, mod) => sum + mod.plugins.length, 0)
)

function showToast(text, ok = true) {
  toast.value = { text, ok }
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toast.value = null }, 3500)
}

onMounted(() => fetchList())
onUnmounted(() => clearTimeout(toastTimer))

async function fetchList(manual = false) {
  if (manual) refreshing.value = true
  else loading.value = true
  error.value = ''
  try {
    const data = await getPluginList()
    // Backend contract: a flat PluginInfo[]. Keep the raw list and group it in
    // a computed value; never assume a nested module response.
    plugins.value = Array.isArray(data) ? data : []
  } catch (e) {
    error.value = e.message || '加载失败'
    if (!manual) plugins.value = []
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

function toggleExpand(moduleId) {
  expandedModules.value[moduleId] = !expandedModules.value[moduleId]
}

async function toggleGlobal(plugin) {
  if (togglingIds.value.has(plugin.full_id)) return
  const next = !plugin.default_enabled
  togglingIds.value = new Set(togglingIds.value).add(plugin.full_id)
  try {
    if (next) await enablePlugin(plugin.full_id, null)
    else await disablePlugin(plugin.full_id, null)
    plugin.default_enabled = next
    showToast(next
      ? `已全局启用「${plugin.name}」（已有群例外不受影响）`
      : `已全局禁用「${plugin.name}」（已有群例外不受影响）`)
  } catch (e) {
    showToast(e.message || '操作失败', false)
  } finally {
    const pending = new Set(togglingIds.value)
    pending.delete(plugin.full_id)
    togglingIds.value = pending
  }
}

async function reloadModule(mod) {
  const sample = mod.plugins?.[0]
  if (!sample || reloadingModules.value.has(mod.module_id)) return
  const label = mod.module_name || mod.module_id
  const confirmed = window.confirm(
    `重载会重启模块「${label}」内的全部 ${mod.plugins.length} 个插件，期间可能短暂不可用。确定继续吗？`
  )
  if (!confirmed) return
  reloadingModules.value = new Set(reloadingModules.value).add(mod.module_id)
  try {
    await reloadPlugin(sample.full_id)
    showToast(`已重载模块「${label}」`)
    await fetchList(true)
  } catch (e) {
    showToast(`重载失败：${e.message || '未知错误'}`, false)
  } finally {
    const pending = new Set(reloadingModules.value)
    pending.delete(mod.module_id)
    reloadingModules.value = pending
  }
}

const PREVIEW_LIMIT = 2
const detailPlugin = ref(null)
const detailVisible = ref(false)

function openDetail(plugin) {
  detailPlugin.value = plugin
  detailVisible.value = true
}

function closeDetail() {
  detailVisible.value = false
  setTimeout(() => { detailPlugin.value = null }, 200)
}
</script>

<template>
  <div class="flex h-full min-h-0 flex-col">
    <div class="mb-4 flex flex-wrap items-end justify-between gap-3">
      <div class="w-full sm:w-64">
        <label for="plugin-search" class="mb-1 block text-xs font-medium text-pink-700">搜索插件</label>
        <div class="relative">
          <span class="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-sm text-pink-600" aria-hidden="true">🔍</span>
          <input
            id="plugin-search"
            v-model="searchQuery"
            type="search"
            placeholder="模块名、插件名或功能描述"
            class="w-full rounded-xl border border-pink-300 bg-white/90 py-2 pl-9 pr-4 text-sm text-pink-900 placeholder-pink-500 focus:border-pink-500 lg:text-base"
          />
        </div>
      </div>
      <div class="flex items-center gap-3">
        <div v-if="!loading && !error && plugins.length" class="text-xs text-pink-700 lg:text-sm" aria-live="polite">
          {{ filteredModules.length }} 个模块 · {{ totalPlugins }} 个插件
        </div>
        <button
          type="button"
          class="rounded-lg border border-pink-200 bg-white/80 px-3 py-2 text-sm font-medium text-pink-800 hover:bg-pink-50 disabled:opacity-60"
          :disabled="loading || refreshing"
          @click="fetchList(true)"
        >{{ refreshing ? '刷新中…' : '刷新列表' }}</button>
      </div>
    </div>

    <div v-if="error" class="mb-4 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-800" role="alert">
      <span>⚠ {{ error }}</span>
      <button type="button" class="rounded-lg bg-white px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-100" @click="fetchList(manual || plugins.length > 0)">重试</button>
    </div>

    <div class="min-h-0 flex-1 overflow-y-auto">
      <div v-if="loading" class="yuni-card" aria-busy="true">
        <div class="flex items-center gap-3 py-4 text-pink-700">
          <span class="animate-pulse text-lg" aria-hidden="true">🌸</span>
          <span>正在加载插件列表…</span>
        </div>
      </div>

      <div v-else-if="!error && !plugins.length" class="yuni-card">
        <div class="py-12 text-center">
          <div class="mb-3 text-4xl" aria-hidden="true">📦</div>
          <p class="text-pink-800 lg:text-lg">暂未加载任何插件</p>
          <p class="mt-1 text-sm text-pink-600">请确认插件 JAR 已放入 plugins 目录并重启服务</p>
        </div>
      </div>

      <div v-else-if="!loading && plugins.length && !filteredModules.length" class="yuni-card">
        <div class="py-12 text-center">
          <div class="mb-3 text-4xl" aria-hidden="true">🔍</div>
          <p class="text-pink-800 lg:text-lg">未找到匹配的插件</p>
          <button type="button" class="mt-3 rounded-lg bg-pink-100 px-3 py-1.5 text-sm font-medium text-pink-800 hover:bg-pink-200" @click="searchQuery = ''">清空搜索</button>
        </div>
      </div>

      <div v-else class="grid grid-cols-1 gap-5 lg:grid-cols-2 2xl:grid-cols-3">
        <section
          v-for="mod in filteredModules"
          :key="mod.module_id"
          class="yuni-card flex flex-col !p-0 overflow-hidden"
        >
          <div class="flex flex-wrap items-center gap-2 border-b border-pink-100 bg-pink-50/80 px-4 py-3 sm:px-5">
            <span class="text-base" aria-hidden="true">📦</span>
            <h3 class="min-w-0 flex-1 truncate text-base font-bold text-pink-800 lg:text-lg" :title="mod.module_id">{{ mod.module_name || mod.module_id }}</h3>
            <span class="text-xs text-pink-700">{{ mod.plugins.length }} 个插件</span>
            <button
              type="button"
              class="rounded-lg border border-pink-200 bg-white px-2.5 py-1 text-xs font-medium text-pink-800 hover:bg-pink-50 disabled:cursor-wait disabled:opacity-60"
              :disabled="reloadingModules.has(mod.module_id)"
              :aria-label="`重载模块 ${mod.module_name || mod.module_id}`"
              title="重启该 jar 模块内的全部插件"
              @click="reloadModule(mod)"
            >{{ reloadingModules.has(mod.module_id) ? '重载中…' : '重载模块' }}</button>
          </div>

          <div class="flex-1 divide-y divide-pink-100 px-4 sm:px-5">
            <div
              v-for="(p, index) in mod.plugins"
              v-show="expandedModules[mod.module_id] || index < PREVIEW_LIMIT"
              :key="p.full_id"
              class="py-3"
            >
              <div class="mb-1.5 flex flex-wrap items-center gap-2">
                <span class="min-w-0 flex-1 text-sm font-semibold text-pink-900 lg:text-base">{{ p.name }}</span>
                <span class="shrink-0 rounded-full px-1.5 py-0.5 text-xs font-medium" :class="p.built_in ? 'bg-pink-100 text-pink-800' : 'bg-slate-100 text-slate-700'">{{ p.built_in ? '内置' : '外部' }}</span>
                <span class="shrink-0 rounded-full px-1.5 py-0.5 text-xs font-medium" :class="pluginStateClass(p.type)">{{ pluginStateLabel(p.type) }}</span>
              </div>
              <p class="line-clamp-2 text-xs leading-relaxed text-pink-700 lg:text-sm">{{ p.description || '暂无描述' }}</p>

              <div v-if="p.failure_summary || p.missing_services?.length || p.enabled_groups?.length || pluginHint(p)" class="mt-2 space-y-1 text-xs">
                <p v-if="p.failure_summary" class="rounded-lg bg-rose-50 px-2 py-1.5 text-rose-800">失败原因：{{ p.failure_summary }}</p>
                <p v-if="p.missing_services?.length" class="rounded-lg bg-amber-50 px-2 py-1.5 text-amber-800">缺少依赖：{{ p.missing_services.join('、') }}</p>
                <p v-if="p.enabled_groups?.length" class="rounded-lg bg-pink-50 px-2 py-1.5 text-pink-800">
                  已显式启用的群：<span class="font-mono">{{ [...p.enabled_groups].join('、') }}</span>
                </p>
                <p v-if="pluginHint(p)" class="text-pink-700">建议：{{ pluginHint(p) }}</p>
              </div>

              <div class="mt-2 flex flex-wrap items-center gap-2">
                <span class="mr-auto text-xs text-pink-700">v{{ p.version }} · {{ p.author || '未知作者' }}</span>
                <button
                  type="button"
                  role="switch"
                  :aria-checked="!!p.default_enabled"
                  :aria-label="`全局默认${p.default_enabled ? '启用' : '禁用'}：${p.name}`"
                  :disabled="togglingIds.has(p.full_id)"
                  :title="p.default_enabled ? '点击设为默认禁用（不影响已有群例外）' : '点击设为默认启用（不影响已有群例外）'"
                  class="rounded-full border px-2.5 py-1 text-xs font-medium transition-colors disabled:cursor-wait disabled:opacity-50"
                  :class="p.default_enabled
                    ? 'border-emerald-300 bg-emerald-50 text-emerald-800 hover:bg-emerald-100'
                    : 'border-slate-300 bg-slate-50 text-slate-700 hover:bg-slate-100'"
                  @click="toggleGlobal(p)"
                >{{ togglingIds.has(p.full_id) ? '处理中…' : (p.default_enabled ? '全局默认：开' : '全局默认：关') }}</button>
                <button
                  type="button"
                  class="rounded-lg border border-pink-200 bg-pink-50 px-2.5 py-1 text-xs font-medium text-pink-800 hover:bg-pink-100"
                  :aria-label="`查看 ${p.name} 详情`"
                  @click="openDetail(p)"
                >详情 →</button>
              </div>
            </div>
          </div>

          <button
            v-if="mod.plugins.length > PREVIEW_LIMIT"
            type="button"
            class="border-t border-pink-100 px-5 py-2.5 text-xs font-medium text-pink-800 transition-colors hover:bg-pink-50 lg:text-sm"
            :aria-expanded="!!expandedModules[mod.module_id]"
            @click="toggleExpand(mod.module_id)"
          >{{ expandedModules[mod.module_id] ? '收起' : `展开全部 ${mod.plugins.length} 个插件` }}</button>
        </section>
      </div>
    </div>

    <PluginDetailModal :plugin="detailPlugin" :visible="detailVisible" @close="closeDetail" />

    <Transition name="toast">
      <div
        v-if="toast"
        class="fixed bottom-6 left-1/2 z-[60] max-w-[90vw] -translate-x-1/2 rounded-xl px-4 py-2.5 text-sm font-medium shadow-lg"
        :class="toast.ok ? 'bg-emerald-600 text-white' : 'bg-rose-600 text-white'"
        role="status"
        aria-live="polite"
      >{{ toast.text }}</div>
    </Transition>
  </div>
</template>

<style scoped>
.toast-enter-active { transition: opacity 0.2s ease-out, transform 0.2s ease-out; }
.toast-leave-active { transition: opacity 0.2s ease-in, transform 0.2s ease-in; }
.toast-enter-from,
.toast-leave-to { opacity: 0; transform: translate(-50%, 8px); }
</style>
