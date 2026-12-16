import { createRouter, createWebHistory } from 'vue-router'
import DefaultLayout from '../layouts/DefaultLayout.vue'
import { getAdminToken } from '../api/request'

const routes = [
  { path: '/login', name: 'token-gate', component: () => import('../views/TokenGate.vue'), meta: { title: '输入管理令牌', public: true } },
  {
    path: '/',
    component: DefaultLayout,
    children: [
      { path: '', name: 'dashboard', component: () => import('../views/Dashboard.vue'), meta: { title: '首页' } },
      {
        path: 'plugins',
        component: () => import('../views/Plugins.vue'),
        redirect: '/plugins/installed',
        children: [
          { path: 'installed', name: 'plugins-installed', component: () => import('../views/plugins/InstalledPlugins.vue'), meta: { title: '已安装插件' } },
          { path: 'market', redirect: '/plugins/installed' },
        ],
      },
      { path: 'groups', name: 'groups', component: () => import('../views/Groups.vue'), meta: { title: '群组管理' } },
      { path: 'adapters', name: 'adapters', component: () => import('../views/Adapters.vue'), meta: { title: '适配器管理' } },
      {
        path: 'database',
        component: () => import('../views/Database.vue'),
        redirect: '/database/sqlite',
        children: [
          { path: 'sqlite', name: 'database-sqlite', component: () => import('../views/database/DatabaseView.vue'), meta: { title: 'SQLite' } },
          { path: 'redis', name: 'database-redis', component: () => import('../views/database/RedisView.vue'), meta: { title: 'Redis' } },
        ],
      },
      { path: 'settings', name: 'settings', component: () => import('../views/Settings.vue'), meta: { title: '系统设置' } },
    ]
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

router.beforeEach((to) => {
  if (to.meta.public) return true
  if (!getAdminToken()) {
    return { name: 'token-gate', query: { redirect: to.fullPath } }
  }
  return true
})

export default router
