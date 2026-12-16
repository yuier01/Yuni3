<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { getGroupList, getGroupMessages, getGroupPluginStatus } from '../api/groups'
import { enablePlugin, disablePlugin } from '../api/plugin'
import MessageBubble from '../components/MessageBubble.vue'
import ImageViewer from '../components/ImageViewer.vue'
import { connectChatWs, subscribeGroup, disconnectChatWs, subscribeWsStatus } from '../api/ws'
import { useDialog } from '../composables/useDialog'
import { formatMessageTime, isSameMessage, withMessageKey } from '../utils/messages'
import { pluginStateClass, pluginStateLabel } from '../utils/plugins'

const groups = ref([])
const messages = ref([])
const plugins = ref([])
const activeGroup = ref(null)
const drawerOpen = ref(false)
const msgLoading = ref(false)
const loadingMore = ref(false)
const groupLoading = ref(false)
const pluginLoading = ref(false)
const groupError = ref('')
const msgError = ref('')
const pluginError = ref('')
const searchQuery = ref('')
const wsStatus = ref('idle')
const togglingIds = ref(new Set())
const toast = ref(null)

const msgPage = ref(1)
const msgTotal = ref(0)
const msgHasMore = ref(false)
const chatBody = ref(null)
const drawerPanel = ref(null)

let wsUnsub = null
let wsStatusUnsub = null
let loadSeq = 0
let pluginSeq = 0
let messageKeySeq = 0
let initDone = false
let toastTimer = null

const filteredGroups = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  if (!q) return groups.value
  return groups.value.filter(g =>
    (g.group_name || '').toLowerCase().includes(q) || String(g.group_id).includes(q)
  )
})

const enabledCount = computed(() => plugins.value.filter(p => p.enabled).length)

const wsStatusLabel = computed(() => ({
  open: '实时消息已连接',
  connecting: '实时连接中…',
  reconnecting: '实时连接重连中…',
  closed: '实时消息未连接',
  idle: '实时连接未建立',
}[wsStatus.value] || wsStatus.value))

const wsDotClass = computed(() => {
  if (wsStatus.value === 'open') return 'bg-emerald-500'
  if (wsStatus.value === 'connecting' || wsStatus.value === 'reconnecting') return 'bg-amber-400'
  return 'bg-slate-400'
})

const viewerSrc = ref('')
const viewerVisible = ref(false)
function openViewer(src) {
  viewerSrc.value = src
  viewerVisible.value = true
}

useDialog(drawerOpen, {
  onClose: () => { drawerOpen.value = false },
  panelRef: drawerPanel,
})

function showToast(message, ok = true) {
  toast.value = { message, ok }
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toast.value = null }, 3500)
}

function resetActiveGroup() {
  wsUnsub?.()
  wsUnsub = null
  activeGroup.value = null
  messages.value = []
  plugins.value = []
  msgTotal.value = 0
  msgPage.value = 1
  msgHasMore.value = false
  msgError.value = ''
  pluginError.value = ''
  pluginSeq += 1
  drawerOpen.value = false
  loadSeq += 1
}

async function loadGroups() {
  groupLoading.value = true
  groupError.value = ''
  try {
    const data = await getGroupList()
    groups.value = Array.isArray(data) ? data : []
    const currentId = activeGroup.value?.group_id
    const current = groups.value.find(g => g.group_id === currentId)
    if (current) activeGroup.value = current
    else if (groups.value.length) await selectGroup(groups.value[0])
    else resetActiveGroup()
  } catch (e) {
    groupError.value = e.message || '加载群组列表失败'
  } finally {
    groupLoading.value = false
  }
}

function appendLiveMessage(message, groupId) {
  if (activeGroup.value?.group_id !== groupId) return
  // With message ids this catches duplicates even when the overlapping history
  // and live copies are not adjacent. The fallback compares content only for
  // legacy events without an id.
  if (messages.value.some(existing => isSameMessage(existing, message))) return
  messages.value = [...messages.value, withMessageKey(message, `ws-${++messageKeySeq}`)]
  msgTotal.value += 1
  msgHasMore.value = messages.value.length < msgTotal.value
  nextTick(() => scrollToBottom())
}

async function selectGroup(group) {
  if (!group) return
  initDone = false
  wsUnsub?.()
  activeGroup.value = group
  messages.value = []
  plugins.value = []
  msgError.value = ''
  pluginError.value = ''
  msgPage.value = 1
  msgTotal.value = 0
  msgHasMore.value = false
  msgLoading.value = true
  loadingMore.value = false
  drawerOpen.value = false
  pluginSeq += 1
  loadSeq += 1
  const seq = loadSeq
  const groupId = group.group_id
  const pendingLive = []

  // Subscribe before the history request so no message is lost in the gap;
  // messages arriving during the first page load are merged after it resolves.
  wsUnsub = subscribeGroup(groupId, (message) => {
    if (activeGroup.value?.group_id !== groupId) return
    if (msgLoading.value && msgPage.value === 1) pendingLive.push(message)
    else appendLiveMessage(message, groupId)
  })

  try {
    const ok = await loadMessages(groupId, 1, seq)
    if (ok && seq === loadSeq) {
      for (const message of pendingLive) appendLiveMessage(message, groupId)
    }
  } finally {
    pendingLive.length = 0
    if (seq === loadSeq) {
      await nextTick()
      scrollToBottom()
      initDone = true
    }
  }
}

async function loadMessages(groupId, page, seq) {
  if (seq !== loadSeq) return false
  if (page === 1) msgLoading.value = true
  else loadingMore.value = true
  let ok = false
  try {
    const resp = await getGroupMessages(groupId, page, 50)
    if (seq !== loadSeq) return false
    const batch = (resp.messages || [])
      .slice()
      .reverse()
      .map(message => withMessageKey(message, `p${page}-${++messageKeySeq}`))
    if (page === 1) {
      messages.value = batch
    } else {
      messages.value = [...batch, ...messages.value]
      msgPage.value = page
    }
    msgTotal.value = Number(resp.total) || 0
    msgHasMore.value = messages.value.length < msgTotal.value
    msgError.value = ''
    ok = true
  } catch (e) {
    if (seq === loadSeq) msgError.value = e.message || '加载聊天记录失败'
  } finally {
    if (seq === loadSeq) {
      msgLoading.value = false
      loadingMore.value = false
    }
  }
  return ok
}

async function loadMore() {
  if (!initDone || msgLoading.value || loadingMore.value || !msgHasMore.value || !activeGroup.value) return
  const groupId = activeGroup.value.group_id
  const nextPage = msgPage.value + 1
  const el = chatBody.value
  const previousHeight = el ? el.scrollHeight : 0
  const seq = ++loadSeq
  const ok = await loadMessages(groupId, nextPage, seq)
  if (seq !== loadSeq) return
  await nextTick()
  if (ok && el && chatBody.value === el) {
    el.scrollTop = el.scrollHeight - previousHeight
  }
}

function retryMessages() {
  if (!activeGroup.value) return
  if (messages.value.length) loadMore()
  else selectGroup(activeGroup.value)
}

function scrollToBottom() {
  const el = chatBody.value
  if (el) el.scrollTop = el.scrollHeight
}

function onChatScroll() {
  if (!initDone) return
  const el = chatBody.value
  if (el && el.scrollTop < 40 && !loadingMore.value) loadMore()
}

async function loadGroupPlugins() {
  if (!activeGroup.value) return
  const groupId = activeGroup.value.group_id
  const seq = ++pluginSeq
  pluginLoading.value = true
  pluginError.value = ''
  try {
    const data = await getGroupPluginStatus(groupId)
    if (seq !== pluginSeq || activeGroup.value?.group_id !== groupId) return
    plugins.value = Array.isArray(data) ? data : []
  } catch (e) {
    if (seq !== pluginSeq || activeGroup.value?.group_id !== groupId) return
    plugins.value = []
    pluginError.value = e.message || '加载插件状态失败'
  } finally {
    if (seq === pluginSeq && activeGroup.value?.group_id === groupId) pluginLoading.value = false
  }
}

watch(drawerOpen, (open) => {
  if (open) loadGroupPlugins()
})

async function togglePlugin(plugin) {
  if (!activeGroup.value || togglingIds.value.has(plugin.full_id)) return
  const groupId = activeGroup.value.group_id
  togglingIds.value = new Set(togglingIds.value).add(plugin.full_id)
  pluginError.value = ''
  try {
    if (plugin.enabled) await disablePlugin(plugin.full_id, groupId)
    else await enablePlugin(plugin.full_id, groupId)
    plugin.enabled = !plugin.enabled
    showToast(`已在本群${plugin.enabled ? '启用' : '停用'}「${plugin.name}」`)
  } catch (e) {
    pluginError.value = e.message || '切换插件状态失败'
    showToast(pluginError.value, false)
  } finally {
    const pending = new Set(togglingIds.value)
    pending.delete(plugin.full_id)
    togglingIds.value = pending
  }
}

onMounted(async () => {
  connectChatWs()
  wsStatusUnsub = subscribeWsStatus(state => { wsStatus.value = state })
  await loadGroups()
})

onUnmounted(() => {
  loadSeq += 1
  pluginSeq += 1
  wsUnsub?.()
  wsUnsub = null
  wsStatusUnsub?.()
  wsStatusUnsub = null
  disconnectChatWs()
  clearTimeout(toastTimer)
})
</script>

<template>
  <div class="flex min-h-[70dvh] flex-1 flex-col lg:h-full lg:min-h-0">
    <h2 class="mb-3 shrink-0 text-xl font-bold text-pink-900 lg:mb-4 lg:text-2xl">🐧 群组管理</h2>
    <div class="relative flex min-h-0 flex-1 flex-col overflow-hidden rounded-2xl border border-pink-200/70 bg-white/60 lg:flex-row">
      <!-- 左侧群组目录 -->
      <div class="flex max-h-60 w-full shrink-0 flex-col border-b border-pink-200/70 bg-white/70 lg:max-h-none lg:w-64 lg:border-b-0 lg:border-r">
        <div class="space-y-2 px-3 pb-2 pt-3 lg:px-4 lg:pt-4">
          <div class="flex items-center justify-between gap-2">
            <label for="group-search" class="text-xs font-semibold text-pink-800">群组列表</label>
            <button
              type="button"
              class="rounded-lg px-2 py-1 text-xs font-medium text-pink-800 hover:bg-pink-50 disabled:opacity-50"
              :disabled="groupLoading"
              @click="loadGroups"
            >{{ groupLoading ? '刷新中…' : '刷新' }}</button>
          </div>
          <div class="relative">
            <span class="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-sm text-pink-600" aria-hidden="true">🔍</span>
            <input
              id="group-search"
              v-model="searchQuery"
              type="search"
              placeholder="搜索群名或群号"
              class="w-full rounded-xl border border-pink-300 bg-white/90 py-1.5 pl-9 pr-3 text-sm text-pink-900 placeholder-pink-500 focus:border-pink-500"
            />
          </div>
        </div>

        <div class="min-h-0 flex-1 overflow-y-auto px-2 pb-2" aria-busy="groupLoading">
          <div v-if="groupLoading && !groups.length" class="px-2 py-6 text-center text-sm text-pink-700">加载群组中…</div>
          <div v-else-if="groupError && !groups.length" class="px-3 py-5 text-center text-sm text-rose-800" role="alert">
            <p>{{ groupError }}</p>
            <button type="button" class="mt-2 rounded-lg bg-white px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-100" @click="loadGroups">重试</button>
          </div>
          <template v-else>
            <div v-if="groupError" class="mx-1 mb-2 flex items-center justify-between gap-2 rounded-lg bg-rose-50 px-2 py-1.5 text-xs text-rose-800" role="alert">
              <span>群列表刷新失败</span>
              <button type="button" class="underline" @click="loadGroups">重试</button>
            </div>
            <button
              v-for="g in filteredGroups"
              :key="g.group_id"
              type="button"
              class="mb-0.5 flex w-full items-center gap-3 rounded-xl px-3 py-2.5 text-left transition-colors"
              :class="activeGroup?.group_id === g.group_id ? 'bg-pink-100' : 'hover:bg-pink-50'"
              :aria-pressed="activeGroup?.group_id === g.group_id"
              @click="selectGroup(g)"
            >
              <span class="flex h-9 w-9 shrink-0 items-center justify-center rounded-full bg-pink-100 text-lg" aria-hidden="true">🐧</span>
              <span class="min-w-0 flex-1">
                <span class="block truncate text-sm font-medium" :class="activeGroup?.group_id === g.group_id ? 'text-pink-900' : 'text-pink-800'">{{ g.group_name || '未命名群组' }}</span>
                <span class="text-xs text-pink-700">{{ g.member_count }} 人 · {{ g.group_id }}</span>
              </span>
            </button>
            <div v-if="!filteredGroups.length && groups.length" class="px-2 py-8 text-center text-sm text-pink-700">未找到匹配的群组</div>
            <div v-if="!groups.length && !groupLoading" class="px-2 py-8 text-center text-sm text-pink-700">
              <p>暂无接入群组</p>
              <p class="mt-1 text-xs">请检查“适配器管理”中的连接实例</p>
            </div>
          </template>
        </div>
      </div>

      <!-- 右侧聊天区域 -->
      <div class="relative flex min-h-[440px] min-w-0 flex-1 flex-col lg:min-h-0">
        <div class="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-pink-200/70 bg-white/60 px-3 py-3 sm:px-5">
          <div class="flex min-w-0 items-center gap-2">
            <div class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-pink-100 text-sm" aria-hidden="true">🐧</div>
            <div class="min-w-0">
              <h3 class="truncate text-sm font-bold text-pink-900 lg:text-base">{{ activeGroup?.group_name || '选择一个群组' }}</h3>
              <p v-if="activeGroup" class="text-xs text-pink-700">{{ activeGroup.member_count }} 名成员 · {{ messages.length }} / {{ msgTotal }} 条已加载</p>
            </div>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <span class="flex items-center gap-1.5 text-xs text-pink-700" role="status" :title="wsStatusLabel">
              <span class="h-2 w-2 rounded-full" :class="wsDotClass"></span>
              {{ wsStatusLabel }}
            </span>
            <button
              v-if="activeGroup"
              type="button"
              aria-label="重新加载当前群聊记录"
              title="重新加载当前群聊记录"
              class="rounded-lg px-2 py-1.5 text-sm text-pink-700 transition-colors hover:bg-pink-50 disabled:opacity-50"
              :disabled="msgLoading"
              @click="selectGroup(activeGroup)"
            >🔄</button>
            <button
              v-if="activeGroup"
              type="button"
              class="rounded-lg bg-pink-100 px-3 py-1.5 text-xs font-medium text-pink-800 transition-colors hover:bg-pink-200"
              @click="drawerOpen = true"
            >群详情</button>
          </div>
        </div>

        <!-- 消息列表 -->
        <div
          ref="chatBody"
          class="min-h-0 flex-1 space-y-4 overflow-y-auto overflow-x-hidden bg-gradient-to-b from-white/30 to-pink-50/20 px-3 py-4 sm:px-5"
          @scroll="onChatScroll"
        >
          <div v-if="loadingMore" class="py-2 text-center text-xs text-pink-700" aria-live="polite">🌸 正在加载更早的消息…</div>
          <div v-else-if="msgError && messages.length" class="flex flex-wrap items-center justify-center gap-2 py-2 text-xs text-rose-800" role="alert">
            <span>{{ msgError }}</span>
            <button type="button" class="rounded-lg bg-white px-2.5 py-1 font-medium text-rose-700 hover:bg-rose-50" @click="retryMessages">重试加载更早消息</button>
          </div>
          <div v-else-if="msgHasMore" class="text-center">
            <button type="button" class="rounded-lg px-2 py-1 text-xs text-pink-700 hover:bg-pink-50" @click="loadMore">向上滚动或点击加载更早消息</button>
          </div>

          <div v-if="msgLoading && !loadingMore" class="py-10 text-center text-sm text-pink-700" aria-busy="true">
            <span class="animate-pulse" aria-hidden="true">🌸</span> 加载聊天记录中…
          </div>

          <div v-else-if="msgError && !messages.length && activeGroup" class="py-10 text-center" role="alert">
            <p class="text-sm font-medium text-rose-800">{{ msgError }}</p>
            <button type="button" class="mt-3 rounded-lg bg-white px-3 py-1.5 text-sm font-medium text-rose-700 hover:bg-rose-50" @click="selectGroup(activeGroup)">重试</button>
          </div>

          <div v-else-if="!messages.length && activeGroup" class="py-12 text-center">
            <div class="mb-2 text-3xl" aria-hidden="true">💬</div>
            <p class="text-sm text-pink-700">暂无聊天记录</p>
          </div>

          <div v-else-if="!activeGroup" class="py-12 text-center text-sm text-pink-700">从左侧选择一个群组开始查看</div>

          <div
            v-for="msg in messages"
            :key="msg._key"
            class="flex"
            :class="msg.self_sent ? 'justify-end' : 'justify-start'"
          >
            <div
              v-if="!msg.self_sent"
              class="flex min-w-0 max-w-[90%] items-start gap-2 sm:max-w-[80%] lg:max-w-[75%] 2xl:max-w-[65%]"
            >
              <div class="mt-1 flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-pink-100 text-xs" aria-hidden="true">{{ (msg.sender_name || '?').charAt(0) }}</div>
              <div class="min-w-0">
                <div class="mb-0.5 flex flex-wrap items-center gap-1.5 text-xs text-pink-700">
                  <span class="font-medium">{{ msg.sender_name }}</span>
                  <time class="text-pink-600">{{ formatMessageTime(msg.time) }}</time>
                </div>
                <div class="rounded-2xl rounded-tl-sm bg-white/90 px-3.5 py-2.5 text-sm text-slate-800 lg:text-base">
                  <MessageBubble :segments="msg.segments" :plain-text="msg.plain_text" :message="msg.message" @img-click="openViewer" @refresh="selectGroup(activeGroup)" />
                </div>
              </div>
            </div>

            <div v-else class="flex min-w-0 max-w-[90%] flex-row-reverse items-start gap-2 sm:max-w-[80%] lg:max-w-[75%] 2xl:max-w-[65%]">
              <div class="mt-1 flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-pink-100 text-xs" aria-hidden="true">{{ (msg.sender_name || '?').charAt(0) }}</div>
              <div class="min-w-0">
                <div class="mb-0.5 flex flex-wrap items-center justify-end gap-1.5 text-xs text-pink-700">
                  <time class="text-pink-600">{{ formatMessageTime(msg.time) }}</time>
                  <span class="font-medium">{{ msg.sender_name }}</span>
                </div>
                <div class="rounded-2xl rounded-tr-sm bg-gradient-to-br from-pink-400 to-pink-500 px-3.5 py-2.5 text-sm text-white lg:text-base">
                  <MessageBubble :segments="msg.segments" :plain-text="msg.plain_text" :message="msg.message" @img-click="openViewer" @refresh="selectGroup(activeGroup)" />
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- 群详情抽屉 -->
        <Transition name="drawer-overlay">
          <div v-if="drawerOpen" class="absolute inset-0 z-10 bg-slate-900/25" @click="drawerOpen = false"></div>
        </Transition>

        <Transition name="drawer">
          <section
            v-if="drawerOpen"
            ref="drawerPanel"
            role="dialog"
            aria-modal="true"
            aria-labelledby="group-drawer-title"
            tabindex="-1"
            class="absolute right-0 top-0 z-20 flex h-full w-full max-w-sm flex-col rounded-r-2xl bg-white/95 shadow-2xl outline-none"
            style="border-left: 1px solid rgba(248,165,182,0.4);"
          >
            <div class="flex items-center justify-between border-b border-pink-100 px-5 py-4">
              <h3 id="group-drawer-title" class="text-base font-bold text-pink-900 lg:text-lg">群组详情</h3>
              <button
                type="button"
                aria-label="关闭群组详情"
                class="flex h-8 w-8 items-center justify-center rounded-full text-pink-700 transition-colors hover:bg-pink-50 hover:text-pink-900"
                @click="drawerOpen = false"
              >✕</button>
            </div>

            <div class="space-y-2 border-b border-pink-100 px-5 py-4 text-sm lg:text-base">
              <div class="flex justify-between gap-3">
                <span class="text-pink-700">群名</span>
                <span class="min-w-0 break-words text-right font-medium text-pink-900">{{ activeGroup?.group_name }}</span>
              </div>
              <div class="flex justify-between gap-3">
                <span class="text-pink-700">群号</span>
                <span class="font-mono text-pink-900">{{ activeGroup?.group_id }}</span>
              </div>
              <div class="flex justify-between gap-3">
                <span class="text-pink-700">成员</span>
                <span class="text-pink-900">{{ activeGroup?.member_count }} / {{ activeGroup?.max_member_count }}</span>
              </div>
            </div>

            <div class="min-h-0 flex-1 overflow-y-auto px-5 py-4">
              <div class="mb-3 flex items-center justify-between gap-3">
                <p class="text-xs font-semibold tracking-wide text-pink-800 lg:text-sm">本群插件启用状态</p>
                <span class="text-xs text-pink-700">{{ enabledCount }} / {{ plugins.length }}</span>
              </div>
              <p class="mb-3 text-xs leading-relaxed text-pink-600">这里的开关只影响当前群，不会修改插件的全局默认值。</p>

              <div v-if="pluginLoading" class="py-8 text-center text-sm text-pink-700" aria-busy="true">
                <span class="animate-pulse" aria-hidden="true">🌸</span> 加载插件状态中…
              </div>
              <div v-else-if="pluginError && !plugins.length" class="py-6 text-center text-sm text-rose-800" role="alert">
                <p>{{ pluginError }}</p>
                <button type="button" class="mt-3 rounded-lg bg-white px-3 py-1.5 text-xs font-medium text-rose-700 hover:bg-rose-50" @click="loadGroupPlugins">重试</button>
              </div>
              <template v-else>
                <div v-if="pluginError" class="mb-3 flex flex-wrap items-center justify-between gap-2 rounded-lg bg-rose-50 px-2.5 py-2 text-xs text-rose-800" role="alert">
                  <span>{{ pluginError }}</span>
                  <button type="button" class="underline" @click="loadGroupPlugins">刷新状态</button>
                </div>
                <div v-if="!plugins.length" class="py-6 text-center text-sm text-pink-700">暂无可管理的插件</div>
                <div v-else class="space-y-1">
                  <div v-for="p in plugins" :key="p.full_id" class="flex items-center justify-between gap-2 rounded-xl px-2 py-2 transition-colors hover:bg-pink-50">
                    <div class="min-w-0">
                      <div class="flex flex-wrap items-center gap-1.5">
                        <span class="truncate text-sm text-pink-900 lg:text-base">{{ p.name }}</span>
                        <span class="shrink-0 rounded-full px-1.5 py-0.5 text-[11px] font-medium" :class="pluginStateClass(p.type)">{{ pluginStateLabel(p.type) }}</span>
                      </div>
                      <p class="mt-0.5 truncate font-mono text-[11px] text-pink-600">{{ p.full_id }}</p>
                    </div>
                    <button
                      type="button"
                      role="switch"
                      :aria-checked="!!p.enabled"
                      :aria-label="`在群 ${activeGroup?.group_name} 中${p.enabled ? '停用' : '启用'} ${p.name}`"
                      :disabled="togglingIds.has(p.full_id)"
                      class="relative h-6 w-11 shrink-0 rounded-full transition-colors disabled:cursor-wait disabled:opacity-60"
                      :class="p.enabled ? 'bg-pink-500' : 'bg-slate-300'"
                      @click="togglePlugin(p)"
                    >
                      <span class="absolute top-0.5 h-5 w-5 rounded-full bg-white shadow transition-all" :class="p.enabled ? 'left-5' : 'left-0.5'"></span>
                    </button>
                  </div>
                </div>
              </template>
            </div>
          </section>
        </Transition>
      </div>
    </div>
  </div>

  <ImageViewer :src="viewerSrc" :visible="viewerVisible" @close="viewerVisible = false" />

  <Transition name="toast">
    <div
      v-if="toast"
      class="fixed bottom-6 left-1/2 z-[70] max-w-[90vw] -translate-x-1/2 rounded-xl px-4 py-2.5 text-sm font-medium text-white shadow-lg"
      :class="toast.ok ? 'bg-emerald-600' : 'bg-rose-600'"
      role="status"
      aria-live="polite"
    >{{ toast.message }}</div>
  </Transition>
</template>

<style scoped>
.drawer-overlay-enter-active { transition: opacity 0.25s ease-out; }
.drawer-overlay-leave-active { transition: opacity 0.2s ease-in; }
.drawer-overlay-enter-from,
.drawer-overlay-leave-to { opacity: 0; }

.drawer-enter-active { transition: transform 0.3s cubic-bezier(0.4, 0, 0.2, 1); }
.drawer-leave-active { transition: transform 0.2s ease-in; }
.drawer-enter-from,
.drawer-leave-to { transform: translateX(100%); }

.toast-enter-active { transition: opacity 0.2s ease-out, transform 0.2s ease-out; }
.toast-leave-active { transition: opacity 0.2s ease-in, transform 0.2s ease-in; }
.toast-enter-from,
.toast-leave-to { opacity: 0; transform: translate(-50%, 8px); }
</style>
