import { onMounted, onUnmounted, ref } from 'vue'
import { getBotStatus } from '../api/dashboard'

// Shared between the layout status indicator and the dashboard so they cannot
// disagree about whether the bot is online.
const botStatus = ref(null)
const loading = ref(false)
const error = ref('')
let consumers = 0
let timer = null
let refreshInterval = 15000

async function refreshBotStatus(force = false) {
  if (loading.value && !force) return
  loading.value = true
  try {
    botStatus.value = await getBotStatus()
    error.value = ''
  } catch (e) {
    error.value = e.message || '无法获取 Bot 状态'
  } finally {
    loading.value = false
  }
}

export function useBotStatus(interval = 15000) {
  refreshInterval = interval
  onMounted(() => {
    consumers += 1
    refreshBotStatus()
    if (!timer) timer = setInterval(() => refreshBotStatus(), refreshInterval)
  })
  onUnmounted(() => {
    consumers -= 1
    if (consumers <= 0) {
      consumers = 0
      clearInterval(timer)
      timer = null
    }
  })
  return {
    botStatus,
    statusLoading: loading,
    statusError: error,
    refreshBotStatus,
  }
}
