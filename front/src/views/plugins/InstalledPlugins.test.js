import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import InstalledPlugins from './InstalledPlugins.vue'
import { disablePlugin, enablePlugin, getPluginList, reloadPlugin } from '../../api/plugin'

vi.mock('../../api/plugin', () => ({
  getPluginList: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  reloadPlugin: vi.fn(),
}))

const flatPlugins = [
  {
    full_id: 'demo/Alpha', artifact_id: 'demo', name: 'Alpha', description: '第一个插件',
    version: '1.0.0', author: 'tester', type: 'ACTIVE', default_enabled: true,
    enabled_groups: [], missing_services: [], required_services: [], failure_summary: null,
  },
  {
    full_id: 'demo/Gamma', artifact_id: 'demo', name: 'Gamma', description: '第二个插件',
    version: '1.0.0', author: 'tester', type: 'FAILED', default_enabled: false,
    enabled_groups: [876900675], missing_services: [], required_services: ['missing.Service'],
    failure_summary: '入口类初始化失败',
  },
  {
    full_id: 'other/Beta', artifact_id: 'other', name: 'Beta', description: '另一个模块',
    version: '2.0.0', author: 'tester', type: 'PENDING', default_enabled: false,
    enabled_groups: [], missing_services: ['com.yuier.yuni.core.bot.YuniBot'], required_services: [],
    failure_summary: null,
  },
]

beforeEach(() => {
  getPluginList.mockReset()
  enablePlugin.mockReset()
  disablePlugin.mockReset()
  reloadPlugin.mockReset()
})

describe('InstalledPlugins', () => {
  it('renders the real flat plugin response grouped by module and exposes diagnostics', async () => {
    getPluginList.mockResolvedValue(flatPlugins)
    const wrapper = mount(InstalledPlugins)
    await flushPromises()

    expect(wrapper.text()).toContain('2 个模块 · 3 个插件')
    expect(wrapper.text()).toContain('Alpha')
    expect(wrapper.text()).toContain('Gamma')
    expect(wrapper.text()).toContain('Beta')
    expect(wrapper.text()).toContain('失败原因：入口类初始化失败')
    expect(wrapper.text()).toContain('缺少依赖：com.yuier.yuni.core.bot.YuniBot')
    expect(wrapper.text()).toContain('已显式启用的群：876900675')
    wrapper.unmount()
  })

  it('toggles the global default explicitly and only updates after success', async () => {
    getPluginList.mockResolvedValue(flatPlugins.map(p => ({ ...p })))
    disablePlugin.mockResolvedValue(null)
    const wrapper = mount(InstalledPlugins)
    await flushPromises()

    const alphaSwitch = wrapper.find('button[aria-label="全局默认启用：Alpha"]')
    await alphaSwitch.trigger('click')
    await flushPromises()

    expect(disablePlugin).toHaveBeenCalledWith('demo/Alpha', null)
    expect(wrapper.find('button[aria-label="全局默认禁用：Alpha"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('reloads a module through its first plugin after confirmation and refreshes the list', async () => {
    getPluginList.mockResolvedValue(flatPlugins.map(p => ({ ...p })))
    reloadPlugin.mockResolvedValue(null)
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true)
    const wrapper = mount(InstalledPlugins)
    await flushPromises()

    await wrapper.find('button[aria-label="重载模块 demo"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledWith(expect.stringContaining('全部 2 个插件'))
    expect(reloadPlugin).toHaveBeenCalledWith('demo/Alpha')
    expect(getPluginList).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('已重载模块「demo」')
    wrapper.unmount()
  })
})
