# Yuni 管理控制台

Yuni3 的 Web 管理面板。它直接调用 `yuni-webapi` 的 `/admin/**` 接口和 `/ws/chat` 实时通道，不维护第二套业务状态。

## 技术栈

- Vue 3.5（全部页面使用 `<script setup>`）
- Vite 8 + Vue Router 5（HTML5 History）
- Tailwind CSS 4
- Vitest + Vue Test Utils（单元与组件测试）
- Playwright（浏览器端到端回归，使用本机 Chrome）

## 本地运行

前置条件：

1. JDK 21，且已在仓库根目录构建并启动后端（默认 `http://localhost:11451`）。
2. 后端需要有一个实际可用的适配器实例，才能在“群组管理”中看到群和实时消息。适配器可在“适配器管理”页面创建，也可由已有 `data/adapter-instances.json` 恢复。
3. Node.js 20+ 与 npm。

```powershell
cd front
npm install
npm run dev -- --host 0.0.0.0
```

打开终端输出的本地地址（默认 `http://localhost:5173`）。Vite 将 `/admin` 与 `/ws` 代理到 `http://localhost:11451`，因此浏览器侧不需要处理跨域。

生产构建：

```powershell
npm run build
npm run preview
```

如果后端设置了 `yuni.admin.token`（或旧配置项 `yuni.adapter.admin-token`），在左侧“管理令牌”输入并保存。令牌只保存在当前浏览器的 `localStorage`（键名 `yuni.admin.token`），不会写入仓库；保存后页面会自动刷新并用新令牌重新拉取数据。

## 页面与职责

| 路径 | 页面 | 主要能力 |
| --- | --- | --- |
| `/` | 今日概览 | Bot 在线状态、今日统计、系统资源；30 秒自动刷新，可手动重试 |
| `/groups` | 群组管理 | 群列表、历史消息分页、实时消息、按群启用/停用插件 |
| `/adapters` | 适配器管理 | 连接实例启停/配置（WS/HTTP 表单 + 高级 JSON）、代际状态、jar 制品安装/激活/卸载 |
| `/plugins/installed` | 已安装插件 | 按制品分组、运行状态、失败诊断与建议、全局默认开关、模块重载 |
| `/database/sqlite` | SQLite | 表目录与只读分页浏览、单元格复制 |
| `/database/redis` | Redis | Key 搜索与只读值查看 |
| `/settings` | 系统设置 | 当前后端配置只读展示（敏感字段由后端脱敏） |

插件市场仍未完成，路由重定向到已安装插件页，导航中不展示半成品入口。

## 目录结构

```text
src/
├─ api/            # 所有 HTTP 请求与聊天 WebSocket 单例
├─ components/     # 图片查看器、消息气泡、插件详情弹窗
├─ composables/    # 弹窗焦点管理、共享 Bot 状态
├─ layouts/        # 响应式侧栏/顶栏、令牌入口、全局认证提示
├─ utils/          # 纯函数：插件分组/状态文案、消息 key/时间格式
├─ views/          # 页面与嵌套路由
├─ router/
└─ style.css
```

约定：

- 页面只通过 `src/api/*.js` 访问后端，不直接散落 `fetch`。
- `src/api/request.js` 统一解包 `{ code, data, message }`，15 秒超时；HTTP 401 或业务码 401 会广播 `yuni:unauthorized`，由布局展示认证失败提示。
- “全局默认开关”与“某个群的开关”是两种语义，不能互相替代。全局开关写 `default_enabled`，群开关通过 `/admin/plugin/enable|disable` 并携带 `group_id`。
- 状态类值来自后端运行状态（`ACTIVE/FAILED/PENDING/...`），不要按旧插件类型解释。
- 任何弹窗使用 `useDialog`，保证 Escape、Tab 焦点圈定和关闭后的焦点恢复。

## 测试与验收

```powershell
npm test             # Vitest：29 个单元/组件用例
npm run test:e2e     # Playwright：管理员界面回归 + 可选真实后端联调
npm run build        # 生产构建，当前应输出 0 error
```

Playwright 配置使用本机 Chrome（`channel: 'chrome'`），不需要额外下载浏览器。端到端用例分两类：

- `tests/e2e/admin.spec.js`：拦截 `/admin/**` 并提供确定性测试数据，覆盖 0 值展示、插件接口形状、插件详情弹窗、适配器表单错误留存、390px 移动端横向溢出。
- `tests/e2e/live.spec.js`：真实调用当前后端；后端或代理不可用、没有在线群组时自动跳过，不会让无后端环境失败。验证概览、插件、群聊历史和实时连接状态。

发布前还应做一次人工真实群联调：启动后端与适配器，打开 `/groups` 选择测试群，用另一 QQ 账号向群里发一条唯一文本，确认不刷新页面即可看到该消息；再发送会触发插件回复的文本，确认回复也实时出现且历史分页条数正确。历史接口和 `new_message` 推送现在都带 `message_id`，刷新与实时重叠时应只显示一条。

真实联调依赖的 OneBot 测试地址和令牌只放在后端配置中，不要复制到前端代码、测试夹具或文档。`data/adapter-instances.json` 可能包含令牌，已加入 `.gitignore`。

## 当前已知边界

- 聊天历史与实时消息接口已返回 `message_id`，前端优先以它作为列表 key 并做精确去重；只有缺少 ID 的旧载荷或合成消息才回退到“时间 + 发送者 + 内容 + 消息段 + 本地序号”。
- 插件列表的 `enabled_groups` 只表达“显式开启白名单”，不能代表“所有被关闭的群”；精确状态以群详情接口为准。
- 设置页是只读视图；不提供在线修改 `application.yml`，避免无审计的配置写入。
- 目前没有账号体系与细粒度 RBAC，管理面仅支持可选的共享管理令牌。
- 前端是纯静态 SPA，部署到 Nginx 等 Web 服务器时必须配置 History 路由回退到 `index.html`。
- `message_id` 目前以 JSON 数字形式传输；如果将来切换到超出 JavaScript 安全整数范围的协议 ID，需要后端改为字符串序列化。

更完整的优先级、验收门槛和后续路线见 [docs/ROADMAP.md](docs/ROADMAP.md)。
