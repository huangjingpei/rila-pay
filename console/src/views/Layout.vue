<template>
  <div class="shell">
    <aside class="sidebar" :class="{ open: sidebarOpen }">
      <div class="brand">
        <div class="brand-logo">R</div>
        <div>
          <div class="brand-name">Rilapay</div>
          <div class="brand-sub">支付运营控制台</div>
        </div>
      </div>
      <nav class="nav">
        <div class="nav-group-label">运营</div>
        <router-link class="nav-item" to="/" exact-active-class="router-link-exact-active" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="3" width="7" height="9" rx="1.5"/><rect x="14" y="3" width="7" height="5" rx="1.5"/><rect x="14" y="12" width="7" height="9" rx="1.5"/><rect x="3" y="16" width="7" height="5" rx="1.5"/></svg>
          运营总览
        </router-link>
        <router-link class="nav-item" to="/orders" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M4 6h16M4 12h16M4 18h10"/></svg>
          交易订单
        </router-link>
        <router-link class="nav-item" to="/refunds" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M9 14l-4-4 4-4"/><path d="M5 10h11a4 4 0 010 8h-1"/></svg>
          退款管理
        </router-link>
        <router-link class="nav-item" to="/ledger" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M3 10h18M8 15h4"/></svg>
          资金明细
        </router-link>
        <div class="nav-group-label">账务与链路</div>
        <router-link class="nav-item" to="/recon" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M4 4v16h16"/><path d="M8 15l3-4 3 2 4-6"/></svg>
          对账中心
        </router-link>
        <router-link class="nav-item" to="/events" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M4 11a8 8 0 0116 0v5a2 2 0 01-2 2h-2v-7h4M4 11v5a2 2 0 002 2h2v-7H4"/></svg>
          回调与事件
        </router-link>
        <div class="nav-group-label">测试与系统</div>
        <router-link class="nav-item" to="/sandbox" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M9 3h6M10 3v6l-5 8a3 3 0 002.5 4h9A3 3 0 0019 17l-5-8V3"/><path d="M7.5 15h9"/></svg>
          测试与沙箱
        </router-link>
        <router-link class="nav-item" to="/system" @click="sidebarOpen = false">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.7 1.7 0 00.3 1.9l.1.1a2 2 0 11-2.8 2.8l-.1-.1a1.7 1.7 0 00-1.9-.3 1.7 1.7 0 00-1 1.5V21a2 2 0 11-4 0v-.1a1.7 1.7 0 00-1-1.6 1.7 1.7 0 00-1.9.3l-.1.1a2 2 0 11-2.8-2.8l.1-.1a1.7 1.7 0 00.3-1.9 1.7 1.7 0 00-1.5-1H3a2 2 0 110-4h.1a1.7 1.7 0 001.6-1 1.7 1.7 0 00-.3-1.9l-.1-.1a2 2 0 112.8-2.8l.1.1a1.7 1.7 0 001.9.3h.1a1.7 1.7 0 001-1.5V3a2 2 0 114 0v.1a1.7 1.7 0 001 1.5 1.7 1.7 0 001.9-.3l.1-.1a2 2 0 112.8 2.8l-.1.1a1.7 1.7 0 00-.3 1.9v.1a1.7 1.7 0 001.5 1H21a2 2 0 110 4h-.1a1.7 1.7 0 00-1.5 1z"/></svg>
          系统与渠道
        </router-link>
      </nav>
      <div class="sidebar-foot">
        <div><span class="dot"></span>{{ baseUrl || 'Rilapay 支付网关' }}</div>
        <div>v0.1 · Vue3 Console</div>
      </div>
    </aside>

    <div class="main">
      <header class="topbar">
        <div class="flex gap-12">
          <button class="icon-btn menu-toggle" @click="sidebarOpen = !sidebarOpen">☰</button>
          <div class="topbar-title">{{ route.meta.title || '控制台' }}</div>
        </div>
        <div class="topbar-right">
          <template v-for="c in channelBadges" :key="c.channel">
            <span class="badge badge-outline" :title="c.hint">
              {{ c.label }}
              <Badge kind="mode" :value="c.mode" style="padding:0 6px" />
            </span>
          </template>
          <button class="btn btn-sm" @click="refreshSession" :disabled="sessionLoading">
            <span v-if="sessionLoading" class="spinner" style="width:12px;height:12px"></span>
            刷新
          </button>
          <button class="btn btn-sm btn-ghost" @click="logout">退出</button>
        </div>
      </header>
      <main class="content">
        <router-view />
      </main>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, setToken } from '../api'
import Badge from '../components/Badge.vue'
import { CHANNEL_LABEL, MODE_META } from '../utils'

const route = useRoute()
const router = useRouter()
const sidebarOpen = ref(false)
const session = ref(null)
const sessionLoading = ref(false)
const baseUrl = computed(() => session.value?.publicBaseUrl || '')
let timer = null

const channelBadges = computed(() => {
  const summary = session.value?.channelSummary || ''
  if (!summary) return []
  return summary.split(',').filter(Boolean).map(part => {
    const [channel, mode] = part.split('=')
    return {
      channel,
      mode,
      label: CHANNEL_LABEL[channel] || channel,
      hint: MODE_META[mode]?.hint || ''
    }
  })
})

async function refreshSession(silent = false) {
  if (!silent) sessionLoading.value = true
  try {
    session.value = await api('/session')
  } catch (e) {
    /* 401 由全局事件处理 */
  } finally {
    sessionLoading.value = false
  }
}

function logout() {
  setToken('')
  router.replace('/login')
}

onMounted(() => {
  refreshSession()
  timer = setInterval(() => refreshSession(true), 30000)
})
onUnmounted(() => clearInterval(timer))
</script>
