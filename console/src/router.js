import { createRouter, createWebHashHistory } from 'vue-router'
import { getToken } from './api'
import Layout from './views/Layout.vue'
import Login from './views/Login.vue'
import Dashboard from './views/Dashboard.vue'
import Orders from './views/Orders.vue'
import Refunds from './views/Refunds.vue'
import Ledger from './views/Ledger.vue'
import Recon from './views/Recon.vue'
import Events from './views/Events.vue'
import Sandbox from './views/Sandbox.vue'
import System from './views/System.vue'

const routes = [
  { path: '/login', component: Login, meta: { public: true, title: '登录' } },
  {
    path: '/',
    component: Layout,
    children: [
      { path: '', component: Dashboard, meta: { title: '运营总览' } },
      { path: 'orders', component: Orders, meta: { title: '交易订单' } },
      { path: 'refunds', component: Refunds, meta: { title: '退款管理' } },
      { path: 'ledger', component: Ledger, meta: { title: '资金明细' } },
      { path: 'recon', component: Recon, meta: { title: '对账中心' } },
      { path: 'events', component: Events, meta: { title: '回调与事件' } },
      { path: 'sandbox', component: Sandbox, meta: { title: '测试与沙箱' } },
      { path: 'system', component: System, meta: { title: '系统与渠道' } }
    ]
  },
  { path: '/:pathMatch(.*)*', redirect: '/' }
]

const router = createRouter({
  history: createWebHashHistory(),
  routes
})

router.beforeEach((to) => {
  const token = getToken()
  if (!to.meta.public && !token) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.path === '/login' && token) {
    return { path: '/' }
  }
  return true
})

export default router
