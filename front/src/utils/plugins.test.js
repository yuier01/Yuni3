import { describe, expect, it } from 'vitest'
import { groupPluginsByArtifact, pluginHint, pluginStateClass, pluginStateLabel } from './plugins'

describe('plugin helpers', () => {
  it('groups the flat backend list by artifact id without losing plugins', () => {
    const result = groupPluginsByArtifact([
      { full_id: 'demo/Alpha', artifact_id: 'demo', name: 'Alpha' },
      { full_id: 'other/Beta', artifact_id: 'other', name: 'Beta' },
      { full_id: 'demo/Gamma', artifact_id: 'demo', name: 'Gamma' },
    ])
    expect(result).toHaveLength(2)
    expect(result[0]).toMatchObject({ module_id: 'demo', module_name: 'demo' })
    expect(result[0].plugins.map(p => p.name)).toEqual(['Alpha', 'Gamma'])
    expect(result[1].plugins).toHaveLength(1)
  })

  it('handles missing and malformed lists defensively', () => {
    expect(groupPluginsByArtifact(null)).toEqual([])
    expect(groupPluginsByArtifact([null, 1, { full_id: 'solo/One' }])).toEqual([
      { module_id: 'solo', module_name: 'solo', plugins: [{ full_id: 'solo/One' }] },
    ])
  })

  it('maps runtime states and keeps unknown states visible', () => {
    expect(pluginStateLabel('ACTIVE')).toBe('运行中')
    expect(pluginStateLabel('FAILED')).toBe('加载失败')
    expect(pluginStateLabel('NEW_STATE')).toBe('NEW_STATE')
    expect(pluginStateClass('PENDING')).toContain('amber')
    expect(pluginStateClass('NEW_STATE')).toContain('slate')
  })

  it('turns diagnostic state into an actionable hint', () => {
    expect(pluginHint({ type: 'PENDING', missing_services: ['com.yuier.yuni.core.bot.YuniBot'] })).toContain('适配器管理')
    expect(pluginHint({ type: 'FAILED' })).toContain('重载')
    expect(pluginHint({ type: 'ACTIVE' })).toBe('')
  })
})
