<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import {
  activateAdapterArtifact,
  addAdapter,
  deleteAdapter,
  getAdapterArtifacts,
  getAdapterList,
  installAdapterArtifact,
  startAdapter,
  stopAdapter,
  uninstallAdapterArtifact,
  updateAdapter,
} from '../api/adapter'
import { useDialog } from '../composables/useDialog'
import { adapterConfigFromForm, adapterFormFromConfig, createEmptyAdapterForm } from '../utils/adapterConfig'

const instances = ref([])
const artifacts = ref([])
const loading = ref(false)
const refreshing = ref(false)
const error = ref('')
const notice = ref(null)
const busyKey = ref('')
let timer = null
let noticeTimer = null
let refreshSeq = 0
let editorInitialSnapshot = ''
const editorError = ref('')
const editorPanel = ref(null)

const editor = reactive({
  open: false,
  edit: false,
  instanceId: '',
  protocolType: 'onebot',
  botId: '',
  expectedRevision: 0,
  configText: '',
  advanced: false,
  ...createEmptyAdapterForm(),
})
const editorOpen = computed(() => editor.open)

useDialog(editorOpen, {
  onClose: () => requestCloseEditor(),
  panelRef: editorPanel,
})

const activeCount = computed(() => instances.value.filter(i => i.state === 'ACTIVE').length)
const enabledCount = computed(() => instances.value.filter(i => i.enabled).length)
const activeArtifacts = computed(() => artifacts.value.filter(a => a.active).length)

const statusText = {
  CREATED: '待启动', STARTING: '启动中', READY: '已就绪', ACTIVE: '运行中',
  DRAINING: '排空中', STOPPED: '已停止', FAILED: '失败',
}

function statusClass(state) {
  if (state === 'ACTIVE') return 'bg-green-100 text-green-700'
  if (state === 'FAILED') return 'bg-red-100 text-red-700'
  if (state === 'DRAINING' || state === 'STARTING' || state === 'READY') return 'bg-amber-100 text-amber-700'
  return 'bg-slate-100 text-slate-600'
}

function generationText(id) {
  return id == null ? '--' : `#${id.value}`
}

function formatSize(bytes) {
  if (!Number.isFinite(bytes)) return '--'
  return bytes < 1024 ? `${bytes} B` : `${(bytes / 1024).toFixed(1)} KB`
}

function showNotice(text, ok = true) {
  notice.value = { text, ok }
  clearTimeout(noticeTimer)
  // 成功提示快速消失；失败提示保留更久，避免用户滚到页面下方时错过。
  noticeTimer = setTimeout(() => { notice.value = null }, ok ? 3500 : 10000)
}

async function refresh(manual = false) {
  const seq = ++refreshSeq
  refreshing.value = true
  if (manual) loading.value = true
  try {
    const [nextInstances, nextArtifacts] = await Promise.all([getAdapterList(), getAdapterArtifacts()])
    if (seq !== refreshSeq) return
    instances.value = nextInstances || []
    artifacts.value = nextArtifacts || []
    error.value = ''
  } catch (e) {
    if (seq === refreshSeq) error.value = e.message || '加载适配器管理信息失败'
  } finally {
    if (seq === refreshSeq) {
      refreshing.value = false
      loading.value = false
    }
  }
}

async function perform(key, action, successText) {
  if (busyKey.value) return false
  busyKey.value = key
  try {
    const result = await action()
    showNotice(typeof successText === 'function' ? successText(result) : successText)
    await refresh()
    return true
  } catch (e) {
    showNotice(e.message || '操作失败', false)
    if (e.status === 401) error.value = e.message
    return false
  } finally {
    busyKey.value = ''
  }
}

function snapshotEditor() {
  return JSON.stringify({
    instanceId: editor.instanceId,
    protocolType: editor.protocolType,
    botId: editor.botId,
    configText: editor.configText,
    advanced: editor.advanced,
    transport: editor.transport,
    url: editor.url,
    authMode: editor.authMode,
    token: editor.token,
    tokenEnv: editor.tokenEnv,
    heartbeatInterval: editor.heartbeatInterval,
    timeout: editor.timeout,
    reconnectWaitSeconds: editor.reconnectWaitSeconds,
  })
}

function requestCloseEditor() {
  if (!editor.open || busyKey.value) return
  if (snapshotEditor() !== editorInitialSnapshot && !window.confirm('有尚未保存的修改，确定丢弃并关闭吗？')) return
  editor.open = false
}

function openAdd() {
  Object.assign(editor, {
    open: true, edit: false, instanceId: '', protocolType: 'onebot', botId: '', expectedRevision: 0,
    configText: '', advanced: false, ...createEmptyAdapterForm(),
  })
  editorError.value = ''
  editorInitialSnapshot = snapshotEditor()
}

function openEdit(item) {
  Object.assign(editor, {
    open: true, edit: true, instanceId: item.instance_id, protocolType: item.protocol_type,
    botId: item.bot_key?.bot_id || '', expectedRevision: item.revision, configText: '',
    advanced: false, ...createEmptyAdapterForm(),
  })
  editorError.value = ''
  editorInitialSnapshot = snapshotEditor()
}

function toggleEditorMode() {
  editorError.value = ''
  if (editor.advanced) {
    try {
      const configuration = JSON.parse(editor.configText || '{}')
      Object.assign(editor, adapterFormFromConfig(configuration))
      editor.advanced = false
    } catch (e) {
      editorError.value = `无法切换到表单：${e.message}`
    }
    return
  }
  try {
    editor.configText = JSON.stringify(adapterConfigFromForm(editor, { validate: false }), null, 2)
    editor.advanced = true
  } catch (e) {
    editorError.value = e.message || '无法切换到高级 JSON 模式'
  }
}

async function submitEditor() {
  if (busyKey.value) return
  editorError.value = ''
  let configuration
  if (editor.advanced) {
    if (editor.edit && !editor.configText.trim()) {
      editorError.value = '更新配置需要填写完整的新配置 JSON'
      return
    }
    try {
      configuration = JSON.parse(editor.configText || '{}')
      if (!configuration || Array.isArray(configuration) || typeof configuration !== 'object') {
        throw new Error('配置必须是 JSON 对象')
      }
    } catch (e) {
      editorError.value = `配置 JSON 无效：${e.message}`
      return
    }
  } else {
    try {
      configuration = adapterConfigFromForm(editor)
    } catch (e) {
      editorError.value = e.message || '请检查接入配置'
      return
    }
  }
  if (!editor.instanceId.trim() && !editor.edit) {
    editorError.value = '实例 ID 不能为空'
    return
  }
  if (!editor.botId.trim()) {
    editorError.value = '机器人账号不能为空'
    return
  }
  busyKey.value = editor.edit ? `edit:${editor.instanceId}` : 'add'
  try {
    let result
    if (editor.edit) {
      result = await updateAdapter({
        instanceId: editor.instanceId,
        expectedRevision: editor.expectedRevision,
        configuration,
      })
    } else {
      result = await addAdapter({
        instanceId: editor.instanceId.trim(),
        protocolType: editor.protocolType.trim(),
        botId: editor.botId.trim(),
        configuration,
      })
    }
    editor.open = false
    showNotice(editor.edit
      ? `配置已更新，当前修订 r${result?.revision ?? editor.expectedRevision + 1}`
      : `适配器实例 ${result?.instance_id || editor.instanceId.trim()} 已创建${result?.state === 'ACTIVE' ? '并启动' : ''}`)
    await refresh()
  } catch (e) {
    editorError.value = e.message || '保存适配器配置失败'
    if (e.status === 401) error.value = e.message
  } finally {
    busyKey.value = ''
  }
}

async function readFileAsBase64(file) {
  const bytes = new Uint8Array(await file.arrayBuffer())
  let binary = ''
  const chunk = 0x8000
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk))
  }
  return btoa(binary)
}

async function onArtifactFile(event) {
  const file = event.target.files?.[0]
  if (!file) return
  if (!file.name.toLowerCase().endsWith('.jar')) {
    showNotice('请选择适配器 jar 制品', false)
    event.target.value = ''
    return
  }
  await perform('install-artifact', async () => {
    const base64 = await readFileAsBase64(file)
    return installAdapterArtifact(base64)
  }, result => `已安装 ${result?.id || file.name}@${result?.version || ''}${result?.active ? '，并已激活' : ''}`)
  event.target.value = ''
}

function removeInstance(item) {
  if (!window.confirm(`确认删除适配器实例「${item.instance_id}」？\n运行中的实例会先排空再断开。`)) return
  perform(`delete:${item.instance_id}`, () => deleteAdapter(item.instance_id), '适配器实例已删除')
}

function stopInstance(item) {
  perform(`stop:${item.instance_id}`, () => stopAdapter(item.instance_id), '适配器实例已停止')
}

function startInstance(item) {
  perform(`start:${item.instance_id}`, () => startAdapter(item.instance_id), '适配器实例已启动')
}

function activate(artifact) {
  perform(`activate:${artifact.digest}`, () => activateAdapterArtifact(artifact.digest), '已激活，新代际生效')
}

function uninstall(artifact) {
  if (!window.confirm(`确认卸载 ${artifact.id}@${artifact.version}？\n仅未激活且未被运行实例使用的制品可以卸载。`)) return
  perform(`uninstall:${artifact.digest}`, () => uninstallAdapterArtifact(artifact.digest), '适配器制品已卸载')
}

onMounted(() => {
  refresh(true)
  timer = setInterval(() => refresh(false), 5000)
})

onUnmounted(() => {
  clearInterval(timer)
  clearTimeout(noticeTimer)
})
</script>

<template>
  <div class="flex h-full min-h-0 flex-col">
    <div class="mb-5 flex shrink-0 flex-wrap items-start justify-between gap-3">
      <div>
        <h2 class="text-xl font-bold text-pink-900 lg:text-2xl">🔌 适配器管理</h2>
        <p class="mt-1 text-sm text-pink-700">安装适配器制品、管理连接实例并查看代际状态。列表每 5 秒自动刷新。</p>
      </div>
      <div class="flex gap-2">
        <button class="rounded-lg bg-pink-100 px-3 py-2 text-sm text-pink-700 hover:bg-pink-200 disabled:opacity-50" :disabled="refreshing" @click="refresh(true)">
          {{ refreshing ? '刷新中…' : '刷新' }}
        </button>
        <button class="rounded-lg bg-pink-500 px-3 py-2 text-sm font-medium text-white hover:bg-pink-600" @click="openAdd">＋ 新建实例</button>
      </div>
    </div>

    <div v-if="error" class="mb-4 flex shrink-0 items-center justify-between gap-3 rounded-xl bg-red-50 px-4 py-3 text-sm text-red-700">
      <span role="alert">⚠ {{ error }}</span>
      <button class="shrink-0 rounded-lg bg-white px-3 py-1 hover:bg-red-100" @click="refresh(true)">重试</button>
    </div>

    <div class="mb-5 grid shrink-0 grid-cols-1 gap-3 sm:grid-cols-3">
      <div class="yuni-card"><div class="text-xs text-pink-700">运行中的实例</div><div class="mt-1 text-2xl font-bold text-pink-800">{{ activeCount }} <span class="text-sm font-normal text-pink-600">/ {{ instances.length }}</span></div></div>
      <div class="yuni-card"><div class="text-xs text-pink-700">期望启用</div><div class="mt-1 text-2xl font-bold text-pink-800">{{ enabledCount }}</div></div>
      <div class="yuni-card"><div class="text-xs text-pink-700">已激活制品</div><div class="mt-1 text-2xl font-bold text-pink-800">{{ activeArtifacts }} <span class="text-sm font-normal text-pink-600">/ {{ artifacts.length }}</span></div></div>
    </div>

    <div class="min-h-0 flex-1 space-y-6 overflow-y-auto pr-1">
      <section>
        <h3 class="mb-3 font-semibold text-pink-800">运行实例</h3>
        <div v-if="loading" class="yuni-card py-8 text-center text-pink-700">加载中…</div>
        <div v-else-if="instances.length === 0" class="yuni-card py-10 text-center text-sm text-pink-700">
          还没有适配器实例。系统可以在无适配器模式下正常运行；先安装制品，再新建实例即可开始接收消息。
        </div>
        <div v-else class="space-y-3">
          <article v-for="item in instances" :key="item.instance_id" class="yuni-card">
            <div class="flex flex-wrap items-start justify-between gap-3">
              <div>
                <div class="flex flex-wrap items-center gap-2">
                  <span class="font-semibold text-pink-800">{{ item.instance_id }}</span>
                  <span class="rounded-full px-2 py-0.5 text-xs font-medium" :class="statusClass(item.state)">{{ statusText[item.state] || item.state }}</span>
                  <span v-if="!item.enabled" class="rounded-full bg-slate-100 px-2 py-0.5 text-xs text-slate-500">期望停用</span>
                </div>
                <div class="mt-2 flex flex-wrap gap-x-4 gap-y-1 text-xs text-pink-500">
                  <span>协议 <b class="text-pink-700">{{ item.protocol_type }}</b></span>
                  <span>账号 <b class="text-pink-700">{{ item.bot_key?.platform }}:{{ item.bot_key?.bot_id }}</b></span>
                  <span>代际 <b class="text-pink-700">{{ generationText(item.generation_id) }}</b></span>
                  <span>配置修订 <b class="text-pink-700">r{{ item.revision }}</b></span>
                </div>
                <div class="mt-2 flex flex-wrap gap-3 text-[11px] text-pink-700">
                  <span>待处理 {{ item.pending_events }}</span><span>拒绝 {{ item.rejected_events }}</span><span>重复 {{ item.duplicate_events }}</span>
                </div>
                <p v-if="item.last_error" class="mt-2 max-w-3xl break-words rounded-lg bg-red-50 px-2 py-1 text-xs text-red-600">{{ item.last_error }}</p>
              </div>
              <div class="flex flex-wrap gap-1.5">
                <button v-if="item.enabled" class="rounded-lg bg-amber-50 px-2.5 py-1.5 text-xs text-amber-700 hover:bg-amber-100 disabled:opacity-50" :disabled="!!busyKey" @click="stopInstance(item)">停止</button>
                <button v-else class="rounded-lg bg-green-50 px-2.5 py-1.5 text-xs text-green-700 hover:bg-green-100 disabled:opacity-50" :disabled="!!busyKey" @click="startInstance(item)">启动</button>
                <button class="rounded-lg bg-pink-50 px-2.5 py-1.5 text-xs text-pink-700 hover:bg-pink-100 disabled:opacity-50" :disabled="!!busyKey" @click="openEdit(item)">更新配置</button>
                <button class="rounded-lg bg-red-50 px-2.5 py-1.5 text-xs text-red-600 hover:bg-red-100 disabled:opacity-50" :disabled="!!busyKey" @click="removeInstance(item)">删除</button>
              </div>
            </div>
          </article>
        </div>
      </section>

      <section>
        <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
          <h3 class="font-semibold text-pink-800">适配器制品</h3>
          <label class="relative inline-flex cursor-pointer rounded-lg bg-pink-100 px-3 py-1.5 text-xs font-medium text-pink-800 hover:bg-pink-200 focus-within:ring-2 focus-within:ring-pink-400">
            ⬆ 安装 jar 制品
            <input class="sr-only" type="file" accept=".jar" aria-label="安装适配器 jar 制品" :disabled="!!busyKey" @change="onArtifactFile" />
          </label>
        </div>
        <div v-if="artifacts.length === 0" class="yuni-card py-8 text-center text-sm text-pink-700">
          制品库为空。可以在此上传 jar，或把适配器 jar 放入项目根目录 <code class="rounded bg-pink-50 px-1">adapter/</code> 后重启。
        </div>
        <div v-else class="space-y-3">
          <article v-for="artifact in artifacts" :key="artifact.digest" class="yuni-card">
            <div class="flex flex-wrap items-start justify-between gap-3">
              <div>
                <div class="flex flex-wrap items-center gap-2">
                  <span class="font-semibold text-pink-800">{{ artifact.id }} <span class="font-normal text-pink-700">@{{ artifact.version }}</span></span>
                  <span class="rounded-full px-2 py-0.5 text-xs" :class="artifact.active ? 'bg-green-100 text-green-700' : 'bg-slate-100 text-slate-500'">{{ artifact.active ? '已激活' : '未激活' }}</span>
                  <span class="rounded-full bg-pink-50 px-2 py-0.5 text-xs text-pink-500">{{ artifact.protocol_type }}</span>
                </div>
                <div class="mt-2 break-all font-mono text-[11px] text-pink-700">sha256 · {{ artifact.digest }}</div>
                <div class="mt-1 text-xs text-pink-500">大小 {{ formatSize(artifact.size) }} · 入口 <code>{{ artifact.provider_class }}</code></div>
              </div>
              <div class="flex gap-1.5">
                <button v-if="!artifact.active" class="rounded-lg bg-green-50 px-2.5 py-1.5 text-xs text-green-700 hover:bg-green-100 disabled:opacity-50" :disabled="!!busyKey" @click="activate(artifact)">激活 / 回滚到此版本</button>
                <button
                  class="rounded-lg bg-red-50 px-2.5 py-1.5 text-xs text-red-600 hover:bg-red-100 disabled:cursor-not-allowed disabled:opacity-40"
                  :disabled="!!busyKey || artifact.active"
                  :title="artifact.active ? '当前激活版本不能卸载，请先激活其他版本' : '卸载这个未激活的制品'"
                  @click="uninstall(artifact)"
                >卸载</button>
              </div>
            </div>
          </article>
        </div>
        <p class="mt-2 text-xs leading-relaxed text-pink-700">激活或回滚只影响之后创建的新代际；已有实例需“启动/更新配置”后才会使用新版本。当前激活版本不能卸载；非激活且未被运行实例使用的旧版本可直接卸载。</p>
      </section>
    </div>

    <Transition name="adapter-notice">
      <div
        v-if="notice"
        role="alert"
        aria-live="assertive"
        class="fixed bottom-5 left-1/2 z-[80] flex w-[min(92vw,44rem)] -translate-x-1/2 items-start gap-3 rounded-2xl border-2 px-4 py-3 text-sm shadow-2xl"
        :class="notice.ok
          ? 'border-emerald-300 bg-emerald-50 text-emerald-900'
          : 'border-rose-400 bg-rose-50 text-rose-900'"
      >
        <span class="mt-0.5 shrink-0 text-base" aria-hidden="true">{{ notice.ok ? '✓' : '⚠' }}</span>
        <p class="min-w-0 flex-1 whitespace-pre-wrap break-words font-medium">{{ notice.text }}</p>
        <button
          type="button"
          class="shrink-0 rounded-lg px-2 py-1 text-xs font-semibold underline underline-offset-2 hover:bg-black/5"
          aria-label="关闭提示"
          @click="notice = null"
        >关闭</button>
      </div>
    </Transition>

    <div v-if="editor.open" class="fixed inset-0 z-50 flex items-center justify-center bg-slate-900/40 p-3 sm:p-4" @click.self="requestCloseEditor">
      <form
        ref="editorPanel"
        role="dialog"
        aria-modal="true"
        aria-labelledby="adapter-editor-title"
        tabindex="-1"
        class="max-h-[92dvh] w-full max-w-xl overflow-y-auto rounded-2xl bg-white p-4 shadow-2xl outline-none sm:p-5"
        @submit.prevent="submitEditor"
      >
        <h3 id="adapter-editor-title" class="text-lg font-semibold text-pink-900">{{ editor.edit ? `更新配置 · ${editor.instanceId}` : '新建适配器实例' }}</h3>
        <p v-if="editor.edit" class="mt-1 text-xs leading-relaxed text-pink-700">当前修订号 r{{ editor.expectedRevision }}。后端不会回显现有配置与令牌，请重新填写完整连接信息；保存后新代际会接管连接。</p>
        <p v-else class="mt-1 text-xs text-pink-700">实例 ID、协议类型与机器人账号创建后不可修改。</p>
        <div v-if="editorError" class="mt-3 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-sm text-rose-800" role="alert">⚠ {{ editorError }}</div>
        <div class="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-3">
          <label class="text-xs font-medium text-pink-800">实例 ID
            <input v-model="editor.instanceId" :disabled="editor.edit" class="mt-1 w-full rounded-lg border border-pink-300 px-2 py-1.5 text-sm text-pink-900 disabled:bg-slate-100" placeholder="onebot-default" />
          </label>
          <label class="text-xs font-medium text-pink-800">协议类型
            <input v-model="editor.protocolType" :disabled="editor.edit" class="mt-1 w-full rounded-lg border border-pink-300 px-2 py-1.5 text-sm text-pink-900 disabled:bg-slate-100" placeholder="onebot" />
          </label>
          <label class="text-xs font-medium text-pink-800">机器人账号
            <input v-model="editor.botId" :disabled="editor.edit" class="mt-1 w-full rounded-lg border border-pink-300 px-2 py-1.5 text-sm text-pink-900 disabled:bg-slate-100" placeholder="QQ 号" />
          </label>
        </div>

        <section class="mt-4 rounded-xl border border-pink-200 bg-pink-50/40 p-3 sm:p-4" aria-labelledby="adapter-connection-title">
          <div class="flex flex-wrap items-start justify-between gap-2">
            <div>
              <h4 id="adapter-connection-title" class="text-sm font-semibold text-pink-900">接入配置</h4>
              <p class="mt-0.5 text-[11px] leading-relaxed text-pink-700">
                {{ editor.advanced ? '直接编辑 JSON。切回表单时只接受可无损映射的字段。' : '填写连接信息，系统会生成后端需要的配置并校验格式。' }}
              </p>
            </div>
            <button
              type="button"
              class="rounded-lg border border-pink-200 bg-white px-2.5 py-1 text-xs font-medium text-pink-800 hover:bg-pink-50 disabled:opacity-50"
              :disabled="!!busyKey"
              @click="toggleEditorMode"
            >{{ editor.advanced ? '返回表单配置' : '改用高级 JSON' }}</button>
          </div>

          <template v-if="!editor.advanced">
            <div class="mt-4 grid grid-cols-1 gap-4 sm:grid-cols-2">
              <fieldset>
                <legend class="text-xs font-medium text-pink-800">通信方式</legend>
                <div class="mt-1 grid grid-cols-2 gap-2" role="radiogroup" aria-label="通信方式">
                  <button
                    type="button"
                    role="radio"
                    :aria-checked="editor.transport === 'ws'"
                    class="rounded-lg border px-3 py-2 text-sm font-medium transition-colors"
                    :class="editor.transport === 'ws' ? 'border-pink-500 bg-pink-50 text-pink-900' : 'border-pink-200 bg-white text-pink-700 hover:bg-pink-50'"
                    @click="editor.transport = 'ws'"
                  >WebSocket</button>
                  <button
                    type="button"
                    role="radio"
                    :aria-checked="editor.transport === 'http'"
                    class="rounded-lg border px-3 py-2 text-sm font-medium transition-colors"
                    :class="editor.transport === 'http' ? 'border-pink-500 bg-pink-50 text-pink-900' : 'border-pink-200 bg-white text-pink-700 hover:bg-pink-50'"
                    @click="editor.transport = 'http'"
                  >HTTP</button>
                </div>
              </fieldset>
              <label class="text-xs font-medium text-pink-800">认证方式
                <select v-model="editor.authMode" class="mt-1 w-full rounded-lg border border-pink-300 bg-white px-2 py-2 text-sm text-pink-900">
                  <option value="none">不认证（仅建议内网测试）</option>
                  <option value="token">直接填写令牌</option>
                  <option value="env">环境变量引用（推荐）</option>
                </select>
              </label>
            </div>

            <label class="mt-3 block text-xs font-medium text-pink-800">{{ editor.transport === 'ws' ? 'WebSocket 地址' : 'HTTP API 地址' }}
              <input
                v-model.trim="editor.url"
                type="url"
                autocomplete="off"
                class="mt-1 w-full rounded-lg border border-pink-300 bg-white px-3 py-2 text-sm text-pink-900"
                :placeholder="editor.transport === 'ws' ? 'ws://127.0.0.1:3001' : 'http://127.0.0.1:3000'"
              />
            </label>

            <label v-if="editor.authMode === 'token'" class="mt-3 block text-xs font-medium text-pink-800">访问令牌
              <input
                v-model="editor.token"
                type="password"
                autocomplete="new-password"
                class="mt-1 w-full rounded-lg border border-pink-300 bg-white px-3 py-2 text-sm text-pink-900"
                placeholder="令牌只随本次提交发送，保存后不会回显"
              />
            </label>
            <div v-else-if="editor.authMode === 'env'" class="mt-3">
              <label class="block text-xs font-medium text-pink-800">环境变量名
                <input
                  v-model.trim="editor.tokenEnv"
                  type="text"
                  autocomplete="off"
                  spellcheck="false"
                  class="mt-1 w-full rounded-lg border border-pink-300 bg-white px-3 py-2 font-mono text-sm text-pink-900"
                  placeholder="ONEBOT_TOKEN"
                />
              </label>
              <p class="mt-1 text-[11px] leading-relaxed text-pink-700">后端会读取该环境变量并转换为 <code>token_ref: env:变量名</code>。变量必须已存在于后端进程环境中，且当前只支持 <code>env:</code> 形式。</p>
            </div>
            <p v-else class="mt-3 text-[11px] leading-relaxed text-pink-700">不认证只适合可信内网；跨网段或经代理访问时请配置令牌。</p>

            <div v-if="editor.transport === 'ws'" class="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-3">
              <label class="text-xs font-medium text-pink-800">心跳间隔（毫秒）
                <input v-model.number="editor.heartbeatInterval" type="number" min="1000" step="1000" class="mt-1 w-full rounded-lg border border-pink-300 bg-white px-2 py-2 text-sm text-pink-900" />
              </label>
              <label class="text-xs font-medium text-pink-800">请求超时（毫秒）
                <input v-model.number="editor.timeout" type="number" min="1000" step="1000" class="mt-1 w-full rounded-lg border border-pink-300 bg-white px-2 py-2 text-sm text-pink-900" />
              </label>
              <label class="text-xs font-medium text-pink-800">重连等待（秒）
                <input v-model.number="editor.reconnectWaitSeconds" type="number" min="1" step="1" class="mt-1 w-full rounded-lg border border-pink-300 bg-white px-2 py-2 text-sm text-pink-900" />
              </label>
            </div>
            <p v-if="editor.transport === 'http'" class="mt-3 text-[11px] leading-relaxed text-pink-700">HTTP 模式由 OneBot 实现主动回调后端；这里填写其 API 地址即可。</p>
          </template>

          <template v-else>
            <label class="mt-4 block text-xs font-medium text-pink-800">配置 JSON
              <textarea v-model="editor.configText" rows="11" spellcheck="false" class="mt-1 w-full rounded-lg border border-pink-300 bg-white p-3 font-mono text-xs text-pink-900 focus:border-pink-500" :placeholder="editor.edit ? '{\n  &quot;url&quot;: &quot;ws://…&quot;,\n  &quot;token_ref&quot;: &quot;env:ONEBOT_TOKEN&quot;\n}' : '{\n  &quot;url&quot;: &quot;ws://…&quot;,\n  &quot;token&quot;: &quot;…&quot;\n}'"></textarea>
            </label>
            <p class="mt-1 text-[11px] leading-relaxed text-pink-700">支持 <code>mode</code>、<code>url</code>、<code>token</code> 或 <code>token_ref</code>；WS 另支持 <code>heartbeat_interval</code>、<code>timeout</code>、<code>reconnect_wait_seconds</code>。令牌仍建议使用 <code>env:变量名</code>。</p>
          </template>
        </section>

        <div class="mt-4 flex justify-end gap-2">
          <button type="button" class="rounded-lg bg-slate-100 px-4 py-2 text-sm text-slate-700 hover:bg-slate-200" :disabled="!!busyKey" @click="requestCloseEditor">取消</button>
          <button type="submit" class="rounded-lg bg-pink-600 px-4 py-2 text-sm font-medium text-white hover:bg-pink-700 disabled:opacity-50" :disabled="!!busyKey">{{ busyKey ? '提交中…' : (editor.edit ? '应用更新' : '创建并启动') }}</button>
        </div>
      </form>
    </div>
  </div>
</template>

<style scoped>
.adapter-notice-enter-active,
.adapter-notice-leave-active { transition: opacity 0.2s ease, transform 0.2s ease; }
.adapter-notice-enter-from,
.adapter-notice-leave-to { opacity: 0; transform: translate(-50%, 10px); }
</style>
