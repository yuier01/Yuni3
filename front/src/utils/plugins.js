export const PLUGIN_STATE_LABELS = {
  ACTIVE: '运行中',
  FAILED: '加载失败',
  PENDING: '等待依赖',
  LOADING: '加载中',
  UNLOADING: '卸载中',
  DISPOSED: '已卸载',
}

export const PLUGIN_STATE_CLASSES = {
  ACTIVE: 'bg-emerald-50 text-emerald-700',
  FAILED: 'bg-rose-50 text-rose-700',
  PENDING: 'bg-amber-50 text-amber-700',
  LOADING: 'bg-blue-50 text-blue-700',
  UNLOADING: 'bg-slate-100 text-slate-600',
  DISPOSED: 'bg-slate-100 text-slate-600',
}

export function pluginStateLabel(state) {
  return PLUGIN_STATE_LABELS[state] || state || '未知'
}

export function pluginStateClass(state) {
  return PLUGIN_STATE_CLASSES[state] || 'bg-slate-100 text-slate-600'
}

export function pluginHint(plugin) {
  if (!plugin) return ''
  if (plugin.type === 'PENDING' && plugin.missing_services?.some(service => service.endsWith('.YuniBot'))) {
    return '该类依赖通常表示 Bot 尚未成功接入，请先检查“适配器管理”中的实例是否正在运行。'
  }
  if (plugin.type === 'PENDING') return '依赖服务就绪后插件会自动继续加载，也可以稍后重载所在模块重试。'
  if (plugin.type === 'FAILED') return '可先尝试重载所属模块；若仍然失败，请结合失败原因查看后端日志。'
  return ''
}

/**
 * `/admin/plugin/list` returns a flat list. The management UI presents plugins
 * as artifact/module groups, so grouping belongs here instead of assuming a
 * response shape the API does not provide.
 */
export function groupPluginsByArtifact(plugins) {
  if (!Array.isArray(plugins)) return []
  const groups = new Map()
  for (const plugin of plugins) {
    if (!plugin || typeof plugin !== 'object') continue
    const moduleId = plugin.artifact_id || plugin.full_id?.split('/')?.[0] || 'unknown'
    if (!groups.has(moduleId)) {
      groups.set(moduleId, { module_id: moduleId, module_name: moduleId, plugins: [] })
    }
    groups.get(moduleId).plugins.push(plugin)
  }
  return [...groups.values()]
}
