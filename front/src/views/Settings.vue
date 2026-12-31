<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { getAllConfig } from '../api/settings'
import { getAdminToken, setAdminToken, verifyAdminToken } from '../api/request'

const router = useRouter()
const activeTab = ref('robot')
const config = ref(null)
const loading = ref(false)
const error = ref('')

const tokenDraft = ref('')
const tokenVisible = ref(false)
const tokenBusy = ref(false)
const tokenMessage = ref(null)
const hasSavedToken = ref(!!getAdminToken())

async function loadConfig() {
  loading.value = true
  error.value = ''
  try {
    config.value = await getAllConfig()
  } catch (e) {
    error.value = e.message || '加载配置失败'
  } finally {
    loading.value = false
  }
}

async function updateToken() {
  const next = tokenDraft.value.trim()
  if (!next) {
    tokenMessage.value = { ok: false, text: '请输入新的管理令牌' }
    return
  }
  tokenBusy.value = true
  tokenMessage.value = null
  const previous = getAdminToken()
  try {
    await verifyAdminToken(next)
    setAdminToken(next)
    hasSavedToken.value = true
    tokenDraft.value = ''
    tokenVisible.value = false
    tokenMessage.value = { ok: true, text: '管理令牌已验证并更新到当前浏览器' }
  } catch (e) {
    setAdminToken(previous)
    tokenMessage.value = { ok: false, text: e.status === 401 ? '管理令牌无效，当前令牌保持不变' : (e.message || '验证失败') }
  } finally {
    tokenBusy.value = false
  }
}

function clearToken() {
  setAdminToken('')
  hasSavedToken.value = false
  tokenDraft.value = ''
  tokenMessage.value = null
  router.replace({ name: 'token-gate' })
}

onMounted(loadConfig)

function get(obj, path) {
  const keys = path.split('.')
  let cur = obj
  for (const k of keys) { if (!cur || typeof cur !== 'object') return null; cur = cur[k] }
  return cur
}
function str(path, fallback = '--') {
  const v = get(config.value, path)
  return v != null ? String(v) : fallback
}

const adapterMode = computed(() => {
  const mode = get(config.value, 'yuni.protocol.onebot.mode')
  return mode === 'ws' ? 'WebSocket' : mode === 'http' ? 'HTTP' : (mode || '--')
})

const sections = computed(() => [
  {
    icon: '🗄', title: '数据库',
    rows: [
      ['类型', 'MySQL'],
      ['JDBC URL', str('spring.datasource.url')],
      ['用户名', str('spring.datasource.username')],
      ['Schema 版本管理', 'Flyway'],
      ['ID 生成策略', str('mybatis-plus.global-config.db-config.id-type')],
    ]
  },
  {
    icon: '⚡', title: 'Redis',
    rows: [
      ['主机', str('spring.data.redis.host')],
      ['端口', str('spring.data.redis.port')],
      ['用户名', str('spring.data.redis.username')],
      ['密码', '已配置（不展示）'],
      ['数据库索引', str('spring.data.redis.database')],
      ['连接超时', str('spring.data.redis.timeout')],
      ['最大活跃连接', str('spring.data.redis.lettuce.pool.max-active')],
      ['最大空闲连接', str('spring.data.redis.lettuce.pool.max-idle')],
    ]
  },
  {
    icon: '📋', title: '日志',
    rows: [
      ['配置文件', str('logging.config')],
      ['MyBatis 日志实现', str('mybatis-plus.configuration.log-impl')],
    ]
  },
  {
    icon: '🤖', title: '机器人',
    rows: [
      ['QQ', str('bot.qq')],
      ['昵称', str('bot.nickname')],
      ['主人 QQ', str('bot.master-qq')],
      ['命令前缀', str('bot.app.command-flag')],
      ['插件目录', str('bot.app.plugin.directory')],
    ]
  },
  {
    icon: '🔌', title: '适配器',
    rows: [
      ['协议类型', str('yuni.protocol.type')],
      ['通信模式', adapterMode.value],
      ['Token', str('yuni.protocol.onebot.token')],
      ['连接地址', str('yuni.protocol.onebot.ws.url')],
      ['心跳间隔', str('yuni.protocol.onebot.ws.heartbeat-interval')],
      ['连接超时', str('yuni.protocol.onebot.ws.timeout')],
      ['重连等待', str('yuni.protocol.onebot.ws.reconnect-wait-seconds') + 's'],
      ['最大重试次数', str('yuni.protocol.onebot.retry.max-retries') + ' 次'],
      ['重试退避基数', str('yuni.protocol.onebot.retry.backoff-base-ms') + 'ms'],
      ['服务端口', str('server.port')],
      ['版本', str('yuni.version')],
    ]
  },
])
</script>

<template>
  <div class="flex flex-col min-h-0 h-full">
    <div class="shrink-0">
      <h2 class="text-xl 2xl:text-2xl font-bold text-pink-800 mb-2">⚙ 系统设置</h2>
      <p class="text-sm text-pink-700 mb-4">
        {{ activeTab === 'robot' ? '机器人运行配置（敏感字段已由后端脱敏，仅供查看）' : '当前管理面板的登录凭据维护' }}
      </p>
      <div class="mb-5 flex w-fit gap-1 rounded-xl bg-pink-100/70 p-1" role="tablist" aria-label="系统设置分类">
        <button
          type="button" role="tab" :aria-selected="activeTab === 'robot'"
          class="rounded-lg px-4 py-2 text-sm font-medium transition-colors"
          :class="activeTab === 'robot' ? 'bg-white text-pink-800 shadow-sm' : 'text-pink-600 hover:bg-white/60'"
          @click="activeTab = 'robot'"
        >🤖 机器人设置</button>
        <button
          type="button" role="tab" :aria-selected="activeTab === 'panel'"
          class="rounded-lg px-4 py-2 text-sm font-medium transition-colors"
          :class="activeTab === 'panel' ? 'bg-white text-pink-800 shadow-sm' : 'text-pink-600 hover:bg-white/60'"
          @click="activeTab = 'panel'"
        >🖥 面板设置</button>
      </div>
    </div>

    <template v-if="activeTab === 'robot'">
      <div v-if="loading" class="yuni-card"><div class="flex items-center gap-3 text-pink-700 py-6"><span class="animate-pulse text-xl">🌸</span><span class="text-base">加载配置中...</span></div></div>
      <div v-else-if="error" class="yuni-card"><div class="flex flex-wrap items-center justify-between gap-3 py-4"><span class="text-rose-800 text-base" role="alert">⚠ {{ error }}</span><button type="button" class="px-4 py-1.5 rounded-lg bg-white text-rose-700 font-medium hover:bg-rose-50 transition-colors" @click="loadConfig">重试</button></div></div>
      <div v-else-if="config" class="flex-1 overflow-y-auto min-h-0 space-y-6">
        <div v-for="sec in sections" :key="sec.title" class="yuni-card">
          <h3 class="flex items-center gap-2.5 text-base lg:text-lg font-bold text-pink-800 mb-5 pb-3 border-b border-pink-100">
            <span class="text-xl">{{ sec.icon }}</span> {{ sec.title }}
          </h3>
          <div class="space-y-2">
            <div
              v-for="[label, value] in sec.rows" :key="label"
              class="flex flex-col items-start gap-1 py-2.5 px-3 rounded-xl hover:bg-pink-50 sm:flex-row sm:items-center sm:gap-0 sm:px-4 transition-colors"
            >
              <span class="text-sm lg:text-base text-pink-700 w-40 shrink-0">{{ label }}</span>
              <span class="text-sm lg:text-base text-pink-900 font-mono break-all">{{ value }}</span>
            </div>
          </div>
        </div>
      </div>
    </template>

    <div v-else class="min-h-0 flex-1 overflow-y-auto space-y-4">
      <section class="yuni-card">
        <h3 class="flex items-center gap-2 text-base font-bold text-pink-800">🔐 管理令牌</h3>
        <p class="mt-2 text-sm leading-6 text-pink-700">
          管理令牌用于登录本面板和访问 <code class="rounded bg-pink-50 px-1">/admin</code> 接口。
          它与连接 OneBot 使用的 <code class="rounded bg-pink-50 px-1">ONEBOT_TOKEN</code> 不是同一个值。
        </p>
        <p class="mt-2 rounded-xl bg-pink-50 px-3 py-2 text-xs leading-5 text-pink-700">
          对应部署环境变量 <code>YUNI_ADMIN_TOKEN</code>。令牌不会从服务端回显，也不会显示在当前页面；服务器上的值保存在 103 的受保护环境文件中。
        </p>

        <div class="mt-4 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-pink-100 bg-white/70 px-3 py-2.5">
          <span class="text-sm text-pink-700">当前浏览器</span>
          <span class="rounded-full px-2.5 py-1 text-xs font-medium" :class="hasSavedToken ? 'bg-emerald-100 text-emerald-800' : 'bg-amber-100 text-amber-800'">
            {{ hasSavedToken ? '已保存管理令牌' : '未保存管理令牌' }}
          </span>
        </div>

        <form class="mt-4 space-y-3" @submit.prevent="updateToken">
          <label class="block text-sm font-medium text-pink-800" for="settings-admin-token">更换管理令牌</label>
          <div class="flex flex-col gap-2 sm:flex-row">
            <div class="relative min-w-0 flex-1">
              <input
                id="settings-admin-token"
                v-model="tokenDraft"
                :type="tokenVisible ? 'text' : 'password'"
                autocomplete="off"
                :disabled="tokenBusy"
                placeholder="输入新的 YUNI_ADMIN_TOKEN 值"
                class="w-full rounded-xl border border-pink-300 bg-white px-3 py-2 pr-16 text-sm text-pink-950 outline-none placeholder:text-pink-300 focus:border-pink-500 focus:ring-2 focus:ring-pink-100 disabled:opacity-60"
              />
              <button type="button" class="absolute right-2 top-1/2 -translate-y-1/2 rounded-lg px-2 py-1 text-xs text-pink-600 hover:bg-pink-50" @click="tokenVisible = !tokenVisible">
                {{ tokenVisible ? '隐藏' : '显示' }}
              </button>
            </div>
            <button type="submit" :disabled="tokenBusy" class="rounded-xl bg-pink-600 px-4 py-2 text-sm font-medium text-white hover:bg-pink-700 disabled:opacity-60">
              {{ tokenBusy ? '验证中…' : '验证并更新' }}
            </button>
          </div>
          <p v-if="tokenMessage" role="status" class="text-sm" :class="tokenMessage.ok ? 'text-emerald-700' : 'text-rose-700'">{{ tokenMessage.text }}</p>
          <p class="text-xs leading-5 text-pink-600">
            这里维护的是当前浏览器保存的登录令牌。若服务器已轮换令牌，请先向部署人员取得新的 <code>YUNI_ADMIN_TOKEN</code>，验证成功后才会替换本地令牌；验证失败不会丢掉当前有效登录。
          </p>
        </form>

        <div class="mt-4 border-t border-pink-100 pt-4">
          <button type="button" class="rounded-lg bg-white px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-50" @click="clearToken">清除本机令牌并退出登录</button>
        </div>
      </section>
    </div>
  </div>
</template>
