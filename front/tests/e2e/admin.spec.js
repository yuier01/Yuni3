import { expect, test } from '@playwright/test'

const ok = data => ({ code: 200, data, message: 'ok' })

async function mockAdmin(page, routes) {
  await page.addInitScript(() => localStorage.setItem('yuni.admin.token', 'e2e-admin-token'))
  await page.route('**/admin/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    const handler = routes[path]
    if (!handler) {
      await route.fulfill({ status: 404, contentType: 'application/json', body: JSON.stringify({ message: `unmocked ${path}` }) })
      return
    }
    const result = typeof handler === 'function' ? await handler(route) : handler
    await route.fulfill({
      status: result?.__status || 200,
      contentType: 'application/json',
      body: JSON.stringify(result?.__status ? result.body : result),
    })
  })
}

test('requires a verified admin token on the dedicated gate before entering the panel', async ({ page }) => {
  const headers = []
  await page.route('**/admin/adapter/list', async (route) => {
    const token = route.request().headers()['x-admin-token']
    headers.push(token)
    if (token === 'valid-token') {
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(ok([])) })
    } else {
      await route.fulfill({ status: 401, contentType: 'application/json', body: JSON.stringify({ code: 401, data: null, message: '管理接口令牌缺失或无效' }) })
    }
  })
  await page.route('**/admin/adapter/artifact/list', route => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify(ok([])),
  }))

  await page.goto('/adapters')
  await expect(page).toHaveURL(/\/login\?redirect=\/adapters/)
  await expect(page.getByRole('heading', { name: '输入管理令牌' })).toBeVisible()

  await page.getByLabel('管理令牌', { exact: true }).fill('wrong-token')
  await page.getByRole('button', { name: '验证并进入管理面板' }).click()
  await expect(page.getByRole('alert')).toContainText('管理令牌无效')
  await expect(page).toHaveURL(/\/login/)

  await page.getByLabel('管理令牌', { exact: true }).fill('valid-token')
  await page.getByRole('button', { name: '验证并进入管理面板' }).click()
  await expect(page).toHaveURL(/\/adapters$/)
  await expect(page.getByRole('heading', { name: /适配器管理/ })).toBeVisible()
  expect(headers).toContain('valid-token')
})

test('keeps the admin token out of the sidebar and maintains it under panel settings', async ({ page }) => {
  await mockAdmin(page, {
    '/admin/settings/all': ok({ bot: { qq: '10001' }, yuni: { protocol: { type: 'onebot' } } }),
    '/admin/adapter/list': ok([]),
  })
  await page.goto('/settings')
  await expect(page.locator('aside').getByText('管理令牌', { exact: false })).toHaveCount(0)
  await expect(page.locator('#admin-token')).toHaveCount(0)
  await expect(page.getByRole('heading', { name: /系统设置/ })).toBeVisible()

  await page.getByRole('tab', { name: /面板设置/ }).click()
  await page.getByLabel('更换管理令牌').fill('rotated-valid-token')
  await page.getByRole('button', { name: '验证并更新' }).click()
  await expect(page.getByText('管理令牌已验证并更新到当前浏览器')).toBeVisible()
  expect(await page.evaluate(() => localStorage.getItem('yuni.admin.token'))).toBe('rotated-valid-token')

  await page.getByRole('button', { name: '清除本机令牌并退出登录' }).click()
  await expect(page).toHaveURL(/\/login/)
  expect(await page.evaluate(() => localStorage.getItem('yuni.admin.token'))).toBeNull()
})

const flatPlugins = [
  {
    full_id: 'demo/Alpha', artifact_id: 'demo', name: 'Alpha 演示插件', description: '用于界面回归测试',
    version: '1.2.3', author: 'tester', type: 'ACTIVE', default_enabled: true, built_in: false,
    enabled_groups: [], missing_services: [], required_services: [], failure_summary: null,
  },
  {
    full_id: 'demo/Gamma', artifact_id: 'demo', name: 'Gamma 故障插件', description: '入口初始化失败',
    version: '1.0.0', author: 'tester', type: 'FAILED', default_enabled: false, built_in: false,
    enabled_groups: [876900675], missing_services: [], required_services: ['example.Capability'],
    failure_summary: '入口类初始化失败',
  },
  {
    full_id: 'other/Beta', artifact_id: 'other', name: 'Beta 等待插件', description: '等待机器人服务',
    version: '2.0.0', author: 'tester', type: 'PENDING', default_enabled: false, built_in: true,
    enabled_groups: [], missing_services: ['com.yuier.yuni.core.bot.YuniBot'], required_services: [],
    failure_summary: null,
  },
]

test('dashboard preserves zero values and shares live bot status with the sidebar', async ({ page }) => {
  let online = true
  await mockAdmin(page, {
    '/admin/dashboard/bot-status': () => ok({
      bot_id: online ? '3557522925' : '', nickname: online ? 'xcw' : '', online,
      status_text: online ? '在线' : '离线', protocol: 'onebot',
    }),
    '/admin/dashboard/stats': ok({
      group_count: 0, today_message_count: '0', today_active_group_count: 0, uptime: '0m',
    }),
    '/admin/dashboard/system-info': ok({
      used_ram: '2.0G', total_ram_max: '8.0G', disk_used: '100.0G', disk_total: '200.0G',
      cpu_usage: '12.5%', db_info: 'SQLite',
    }),
  })

  await page.goto('/')
  const groupCard = page.locator('.yuni-card').filter({ hasText: '接入群组' })
  await expect(groupCard.getByText('0', { exact: true })).toBeVisible()
  await expect(page.locator('aside').getByText('Bot 在线').last()).toBeVisible()
  await expect(page.getByText('在线', { exact: true })).toBeVisible()

  online = false
  await page.getByRole('button', { name: '刷新数据' }).click()
  await expect(page.locator('aside').getByText('Bot 离线').last()).toBeVisible()
  await expect(page.getByText('离线', { exact: true })).toBeVisible()
})

test('plugins page groups the flat API response, shows diagnostics and opens an accessible dialog', async ({ page }) => {
  const toggleRequests = []
  const reloadRequests = []
  await mockAdmin(page, {
    '/admin/plugin/list': ok(flatPlugins),
    '/admin/plugin/disable': (route) => {
      toggleRequests.push(route.request().postDataJSON())
      return ok(null)
    },
    '/admin/plugin/reload': (route) => {
      reloadRequests.push(route.request().postDataJSON())
      return ok(null)
    },
  })

  await page.goto('/plugins/installed')
  await expect(page.getByText('2 个模块 · 3 个插件')).toBeVisible()
  await expect(page.getByText('Alpha 演示插件', { exact: true })).toBeVisible()
  await expect(page.getByText('失败原因：入口类初始化失败')).toBeVisible()
  await expect(page.getByText('缺少依赖：com.yuier.yuni.core.bot.YuniBot')).toBeVisible()

  await page.getByRole('button', { name: '查看 Alpha 演示插件 详情' }).click()
  const dialog = page.getByRole('dialog', { name: 'Alpha 演示插件' })
  await expect(dialog).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()

  await page.getByRole('switch', { name: '全局默认启用：Alpha 演示插件' }).click()
  await expect(page.getByRole('switch', { name: '全局默认禁用：Alpha 演示插件' })).toBeVisible()
  expect(toggleRequests).toEqual([{ plugin_id: 'demo/Alpha', group_id: null }])

  page.once('dialog', confirm => confirm.accept())
  await page.getByRole('button', { name: '重载模块 demo' }).click()
  await expect(page.getByText('已重载模块「demo」')).toBeVisible()
  expect(reloadRequests).toEqual([{ plugin_id: 'demo/Alpha' }])

  await page.getByLabel('搜索插件').fill('不存在的插件关键字')
  await expect(page.getByText('未找到匹配的插件')).toBeVisible()
})

test('adapter editor keeps its input and shows failures inside the dialog', async ({ page }) => {
  const addRequests = []
  await mockAdmin(page, {
    '/admin/adapter/list': ok([]),
    '/admin/adapter/artifact/list': ok([]),
    '/admin/adapter/add': (route) => {
      addRequests.push(route.request().postDataJSON())
      return { code: 400, data: null, message: '模拟后端拒绝：令牌缺失' }
    },
  })

  await page.goto('/adapters')
  await page.getByRole('button', { name: /新建实例/ }).click()
  const dialog = page.getByRole('dialog', { name: '新建适配器实例' })
  await expect(dialog).toBeVisible()

  await dialog.getByLabel('实例 ID').fill('demo-instance')
  await dialog.getByLabel('协议类型').fill('onebot')
  await dialog.getByLabel('机器人账号').fill('3557522925')
  await dialog.getByRole('button', { name: '创建并启动' }).click()
  await expect(dialog.getByRole('alert')).toContainText('连接地址不能为空')

  await dialog.getByLabel('WebSocket 地址').fill('ws://127.0.0.1:3001')
  await dialog.getByLabel('认证方式').selectOption('env')
  await dialog.getByLabel('环境变量名').fill('ONEBOT_TOKEN')
  await dialog.getByRole('button', { name: '创建并启动' }).click()
  await expect(dialog.getByRole('alert')).toContainText('模拟后端拒绝：令牌缺失')
  await expect(dialog).toBeVisible()
  await expect(dialog.getByLabel('WebSocket 地址')).toHaveValue('ws://127.0.0.1:3001')
  await expect(dialog.getByLabel('环境变量名')).toHaveValue('ONEBOT_TOKEN')
  expect(addRequests).toHaveLength(1)
  expect(addRequests[0].configuration).toEqual({
    mode: 'ws', url: 'ws://127.0.0.1:3001', heartbeat_interval: 30000, timeout: 10000,
    reconnect_wait_seconds: 10, token_ref: 'env:ONEBOT_TOKEN',
  })

  await dialog.getByRole('button', { name: '改用高级 JSON' }).click()
  await expect(dialog.getByLabel('配置 JSON')).toHaveValue(/127\.0\.0\.1:3001/)
  await dialog.getByLabel('配置 JSON').fill('{ bad json')
  await dialog.getByRole('button', { name: '创建并启动' }).click()
  await expect(dialog.getByRole('alert')).toContainText('配置 JSON 无效')
  await expect(dialog).toBeVisible()
  expect(addRequests).toHaveLength(1)

  page.once('dialog', confirm => confirm.accept())
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toBeHidden()
})

test('mobile layout keeps the main admin pages within the viewport', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await mockAdmin(page, {
    '/admin/dashboard/bot-status': ok({ bot_id: '1', nickname: 'bot', online: true, status_text: '在线', protocol: 'onebot' }),
    '/admin/dashboard/stats': ok({ group_count: 1, today_message_count: '2', today_active_group_count: 1, uptime: '3m' }),
    '/admin/dashboard/system-info': ok({ used_ram: '1G', total_ram_max: '2G', disk_used: '1G', disk_total: '2G', cpu_usage: '1%', db_info: 'SQLite' }),
    '/admin/plugin/list': ok(flatPlugins),
    '/admin/groups/list': ok([{ group_id: 876900675, group_name: 'bot test 2', member_count: 3, max_member_count: 200 }]),
    '/admin/groups/messages': ok({ messages: [], total: 0 }),
    '/admin/adapter/list': ok([]),
    '/admin/adapter/artifact/list': ok([]),
  })
  await page.routeWebSocket('**/ws/chat', () => {})

  for (const path of ['/', '/plugins/installed', '/groups', '/adapters']) {
    await page.goto(path)
    await page.waitForLoadState('networkidle')
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)
    expect(overflow, `${path} overflows horizontally by ${overflow}px`).toBeLessThanOrEqual(1)
  }
})
