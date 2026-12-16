<script setup>
import { computed, ref } from 'vue'
import { useDialog } from '../composables/useDialog'
import { pluginHint, pluginStateClass, pluginStateLabel } from '../utils/plugins'

const props = defineProps({
  plugin: { type: Object, default: null },
  visible: { type: Boolean, default: false },
})

const emit = defineEmits(['close'])
const panelRef = ref(null)

useDialog(computed(() => props.visible), {
  onClose: () => emit('close'),
  panelRef,
})
</script>

<template>
  <Teleport to="body">
    <div
      v-if="plugin"
      class="fixed inset-0 z-50 flex items-center justify-center p-4 sm:p-6"
      :class="visible ? 'pointer-events-auto' : 'pointer-events-none'"
    >
      <Transition name="overlay">
        <div v-if="visible" class="absolute inset-0 bg-slate-900/45" @click="emit('close')"></div>
      </Transition>

      <Transition name="card">
        <section
          v-if="visible"
          ref="panelRef"
          role="dialog"
          aria-modal="true"
          aria-labelledby="plugin-detail-title"
          tabindex="-1"
          class="relative max-h-[88dvh] w-full max-w-lg overflow-y-auto rounded-2xl shadow-xl outline-none"
          style="background: rgba(255,255,255,0.98); border: 1px solid rgba(248,165,182,0.4)"
        >
          <button
            type="button"
            aria-label="关闭插件详情"
            class="absolute right-4 top-4 flex h-8 w-8 items-center justify-center rounded-full text-lg leading-none text-pink-600 transition-colors hover:bg-pink-50 hover:text-pink-800"
            @click="emit('close')"
          >✕</button>

          <div class="border-b border-pink-100 px-5 pb-4 pt-5 sm:px-6 sm:pt-6">
            <h3 id="plugin-detail-title" class="mb-2 pr-8 text-lg font-bold text-pink-900 lg:text-xl">{{ plugin.name }}</h3>
            <div class="flex flex-wrap items-center gap-1.5">
              <span class="rounded-full px-2 py-0.5 text-xs font-medium" :class="plugin.built_in ? 'bg-pink-100 text-pink-800' : 'bg-slate-100 text-slate-700'">
                {{ plugin.built_in ? '内置' : '外部' }}
              </span>
              <span class="rounded-full px-2 py-0.5 text-xs font-medium" :class="pluginStateClass(plugin.type)">
                {{ pluginStateLabel(plugin.type) }}
              </span>
            </div>
          </div>

          <div class="space-y-5 px-5 py-4 sm:px-6">
            <div>
              <p class="mb-1.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">描述</p>
              <p class="text-sm leading-relaxed text-pink-900 lg:text-base">{{ plugin.description || '暂无描述' }}</p>
            </div>

            <div v-if="plugin.failure_summary" class="rounded-xl border border-rose-200 bg-rose-50 p-3 text-sm text-rose-800">
              <p class="font-semibold">加载失败原因</p>
              <p class="mt-1 break-words">{{ plugin.failure_summary }}</p>
            </div>

            <div v-if="plugin.missing_services?.length" class="rounded-xl border border-amber-200 bg-amber-50 p-3 text-sm text-amber-900">
              <p class="font-semibold">尚未满足的依赖</p>
              <p class="mt-1 break-all font-mono text-xs">{{ plugin.missing_services.join('、') }}</p>
            </div>

            <p v-if="pluginHint(plugin)" class="rounded-xl bg-pink-50 px-3 py-2 text-sm text-pink-800">
              建议：{{ pluginHint(plugin) }}
            </p>

            <div v-if="plugin.tips?.length">
              <p class="mb-1.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">使用提示</p>
              <ul class="space-y-1">
                <li v-for="(tip, i) in plugin.tips" :key="i" class="flex items-start gap-1.5 text-sm text-pink-800 lg:text-base">
                  <span class="mt-0.5 shrink-0 text-pink-600" aria-hidden="true">▸</span>
                  <span>{{ tip }}</span>
                </li>
              </ul>
            </div>

            <dl class="grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
              <div>
                <dt class="mb-0.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">版本</dt>
                <dd class="text-pink-900 lg:text-base">v{{ plugin.version || '--' }}</dd>
              </div>
              <div>
                <dt class="mb-0.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">作者</dt>
                <dd class="break-words text-pink-900 lg:text-base">{{ plugin.author || '--' }}</dd>
              </div>
              <div>
                <dt class="mb-0.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">所属模块</dt>
                <dd class="break-words text-pink-900 lg:text-base">{{ plugin.artifact_id || '--' }}</dd>
              </div>
              <div>
                <dt class="mb-0.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">插件 ID</dt>
                <dd class="break-all font-mono text-xs text-pink-700">{{ plugin.full_id }}</dd>
              </div>
              <div v-if="plugin.required_services?.length" class="sm:col-span-2">
                <dt class="mb-0.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">声明的依赖</dt>
                <dd class="break-all font-mono text-xs text-pink-800">{{ plugin.required_services.join('、') }}</dd>
              </div>
              <div v-if="plugin.enabled_groups?.length" class="sm:col-span-2">
                <dt class="mb-0.5 inline-block rounded-lg bg-pink-50 px-2 py-0.5 text-xs font-medium text-pink-800">显式启用的群</dt>
                <dd class="break-words font-mono text-xs text-pink-800">{{ [...plugin.enabled_groups].join('、') }}</dd>
              </div>
            </dl>
          </div>
        </section>
      </Transition>
    </div>
  </Teleport>
</template>

<style scoped>
.overlay-enter-active { transition: opacity 0.2s ease-out; }
.overlay-leave-active { transition: opacity 0.2s ease-in; }
.overlay-enter-from,
.overlay-leave-to { opacity: 0; }

.card-enter-active { transition: opacity 0.25s ease-out, transform 0.3s cubic-bezier(0.34, 1.3, 0.64, 1); }
.card-leave-active { transition: opacity 0.2s ease-in, transform 0.2s ease-in; }
.card-enter-from { opacity: 0; transform: scale(0.95) translateY(10px); }
.card-leave-to { opacity: 0; transform: scale(0.97) translateY(4px); }
</style>
