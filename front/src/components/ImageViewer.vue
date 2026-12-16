<script setup>
import { computed, ref } from 'vue'
import { useDialog } from '../composables/useDialog'

const props = defineProps({
  src: { type: String, default: null },
  visible: { type: Boolean, default: false },
})

const emit = defineEmits(['close'])
const panelRef = ref(null)
const open = computed(() => props.visible && !!props.src)

useDialog(open, {
  onClose: () => emit('close'),
  panelRef,
})
</script>

<template>
  <Teleport to="body">
    <Transition name="viewer">
      <div
        v-if="open"
        ref="panelRef"
        role="dialog"
        aria-modal="true"
        aria-label="图片预览"
        tabindex="-1"
        class="fixed inset-0 z-[60] flex items-center justify-center bg-black/75 p-4 outline-none sm:p-8"
        @click.self="emit('close')"
      >
        <button
          type="button"
          aria-label="关闭图片预览"
          class="absolute right-4 top-4 flex h-10 w-10 items-center justify-center rounded-full text-xl text-white transition-colors hover:bg-white/10"
          @click="emit('close')"
        >✕</button>
        <img
          :src="src"
          class="max-h-full max-w-full rounded-lg object-contain"
          referrerpolicy="no-referrer"
          alt="聊天图片预览"
        />
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.viewer-enter-active { transition: opacity 0.2s ease-out; }
.viewer-leave-active { transition: opacity 0.15s ease-in; }
.viewer-enter-from,
.viewer-leave-to { opacity: 0; }
</style>
