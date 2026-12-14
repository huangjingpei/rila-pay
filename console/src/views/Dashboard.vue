<template>
  <div>
    <div class="page-head">
      <div>
        <h1 class="page-title">运营总览</h1>
        <div class="page-desc">
          收款、退款、净入账与渠道运行态一屏掌握
          <span v-if="data?.serverTime" class="muted"> · 更新于 {{ fmtTime(data.serverTime) }}</span>
        </div>
      </div>
      <div class="page-actions">
        <button class="btn" :disabled="loading" @click="load()">
          <span v-if="loading" class="spinner" style="width:12px;height:12px"></span>
          刷新数据
        </button>
        <button class="btn" @click="$router.push('/sandbox')">测试与沙箱</button>
        <button class="btn btn-primary" @click="$router.push('/orders')">查看全部订单</button>
      </div>
    </div>

    <div v-if="error" class="notice notice-danger" style="margin-bottom:16px">{{ error }}</div>

    <div v-if="!data" class="card"><div class="loading-line"><span class="spinner"></span>加载运营总览…</div></div>

    <template v-else>
      <!-- 渠道模式提示 -->
      <div v-if="nonRealChannels.length" class="notice notice-warn" style="margin-bottom:16px">
        <div>
          <b>当前不是全真实资金模式：</b>
          <span v-for="(c, i) in nonRealChannels" :key="c.channel">
            <span v-if="i"> · </span>
            {{ CHANNEL_LABEL[c.channel] || c.channel }} = <b>{{ c.mode }}</b>（{{ MODE_META[c.mode]?.hint || c.message }}）
          </span>
        </div>
      </div>
      <div v-else class="notice notice-success" style="margin-bottom:16px">
        <div><b>所有渠道均为 REAL 真实模式</b>，收款与退款会进入企业对公账户。</div>
      </div>

      <!-- 资金指标 -->
      <div class="grid grid-4" style="margin-bottom:16px">
        <div class="card stat">
          <div class="stat-label">实收总额（已支付）</div>
          <div class="stat-value" style="color:var(--success)">{{ yuan(funds.paidAmount) }}</div>
          <div class="stat-sub">
            <span>已支付 {{ funds.paidOrderCount }} 笔</span>
            <span>今日 +{{ yuan(funds.todayPaidAmount) }}（{{ funds.todayPaidCount }} 笔）</span>
          </div>
          <div class="stat-accent accent-green">收</div>
        </div>
        <div class="card stat">
          <div class="stat-label">累计退款（成功）</div>
          <div class="stat-value" style="color:var(--warn)">{{ yuan(funds.refundedAmount) }}</div>
          <div class="stat-sub">
            <span>退款单 {{ funds.refundOrderCount }} 笔</span>
            <span>退款中 {{ yuan(funds.refundingAmount) }}</span>
          </div>
          <div class="stat-accent accent-orange">退</div>
        </div>
        <div class="card stat">
          <div class="stat-label">净入账（实收 − 已退）</div>
          <div class="stat-value">{{ yuan(funds.netAmount) }}</div>
          <div class="stat-sub">
            <span>今日退款 -{{ yuan(funds.todayRefundAmount) }}</span>
          </div>
          <div class="stat-accent accent-blue">净</div>
        </div>
        <div class="card stat">
          <div class="stat-label">订单总数</div>
          <div class="stat-value">{{ funds.orderCount }}</div>
          <div class="stat-sub">
            <span>待支付 {{ funds.pendingOrderCount }}</span>
            <span>已关闭 {{ funds.closedOrderCount }}</span>
            <span>已全退 {{ funds.refundedOrderCount }}</span>
          </div>
          <div class="stat-accent accent-purple">单</div>
        </div>
      </div>

      <!-- 趋势 + 状态分布 -->
      <div class="grid grid-2-1" style="margin-bottom:16px">
        <div class="card">
          <div class="card-head">
            <div>
              <div class="card-title">近 7 日资金趋势</div>
              <div class="card-sub">按支付成功时间统计实收，按退款成功时间统计退款（单位：元）</div>
            </div>
            <div class="chart-legend" style="margin:0">
              <span><i style="background:#2563eb"></i>收款</span>
              <span><i style="background:#f59e0b"></i>退款</span>
            </div>
          </div>
          <div class="card-body">
            <svg class="chart" viewBox="0 0 720 200" preserveAspectRatio="xMidYMid meet">
              <line x1="20" y1="170" x2="700" y2="170" stroke="#e2e8f0" stroke-width="1" />
              <g v-for="(p, i) in funds.dailyTrend || []" :key="p.date">
                <rect :x="barX(i) - 15" :y="170 - barH(p.paidAmount)" :width="14" :height="barH(p.paidAmount)"
                      rx="3" fill="#2563eb">
                  <title>{{ p.date }} 收款 {{ yuan(p.paidAmount) }}（{{ p.orderCount }} 单）</title>
                </rect>
                <rect :x="barX(i) + 1" :y="170 - barH(p.refundAmount)" :width="14" :height="barH(p.refundAmount)"
                      rx="3" fill="#f59e0b">
                  <title>{{ p.date }} 退款 {{ yuan(p.refundAmount) }}</title>
                </rect>
                <text :x="barX(i)" y="188" text-anchor="middle" font-size="11" fill="#64748b">{{ p.label }}</text>
              </g>
              <text v-if="trendEmpty" x="360" y="95" text-anchor="middle" font-size="13" fill="#94a3b8">近 7 日暂无支付/退款成功记录</text>
            </svg>
          </div>
        </div>
        <div class="card">
          <div class="card-head">
            <div>
              <div class="card-title">订单状态分布</div>
              <div class="card-sub">全部 {{ funds.orderCount }} 笔订单</div>
            </div>
          </div>
          <div class="card-body">
            <div v-for="row in statusRows" :key="row.status" class="bar-row">
              <div class="bar-label">{{ row.label }}</div>
              <div class="bar-track">
                <div class="bar-fill" :style="{ width: row.pct + '%', background: row.color }"></div>
              </div>
              <div class="bar-val">{{ row.count }}</div>
            </div>
          </div>
        </div>
      </div>

      <!-- 渠道资金卡片 -->
      <div class="grid grid-2" style="margin-bottom:16px">
        <div v-for="ch in funds.byChannel" :key="ch.channel" class="card">
          <div class="card-head">
            <div class="flex gap-8 wrap">
              <div class="card-title">{{ CHANNEL_LABEL[ch.channel] || ch.channel }}</div>
              <Badge kind="mode" :value="ch.mode" />
            </div>
            <button class="btn btn-sm" @click="$router.push({ path: '/orders', query: { channel: ch.channel } })">查看订单</button>
          </div>
          <div class="card-body">
            <div class="notice" :class="modeNoticeClass(ch.mode)" style="margin-bottom:14px;padding:9px 12px">
              <div>{{ MODE_META[ch.mode]?.hint || ch.mode }}</div>
            </div>
            <div class="stat-strip">
              <div class="strip-item"><div class="k">实收</div><div class="v" style="color:var(--success)">{{ yuan(ch.paidAmount) }}</div></div>
              <div class="strip-item"><div class="k">已退</div><div class="v" style="color:var(--warn)">{{ yuan(ch.refundedAmount) }}</div></div>
              <div class="strip-item"><div class="k">净入账</div><div class="v">{{ yuan(ch.netAmount) }}</div></div>
              <div class="strip-item"><div class="k">订单 / 已付</div><div class="v">{{ ch.orderCount }} / {{ ch.paidOrderCount }}</div></div>
            </div>
            <div class="muted" style="font-size:12px;margin-top:10px">
              待支付 {{ ch.pendingCount }} 笔 · 退款中 {{ yuan(ch.refundingAmount) }} · 最近更新见右上角
            </div>
          </div>
        </div>
      </div>

      <!-- 最近订单 + 侧栏 -->
      <div class="grid grid-2-1">
        <div class="card" style="overflow:hidden">
          <div class="card-head">
            <div>
              <div class="card-title">最近订单</div>
              <div class="card-sub">点击任意一行查看支付参数、退款与回调链路</div>
            </div>
            <button class="btn btn-sm" @click="$router.push('/orders')">全部订单</button>
          </div>
          <div class="table-wrap">
            <table class="table">
              <thead>
                <tr>
                  <th>订单号</th>
                  <th>商品</th>
                  <th>渠道</th>
                  <th>模式</th>
                  <th>金额</th>
                  <th>状态</th>
                  <th>创建时间</th>
                </tr>
              </thead>
              <tbody>
                <tr v-if="!data.recentOrders.length"><td colspan="7"><div class="empty-state">暂无订单</div></td></tr>
                <tr v-for="o in data.recentOrders" :key="o.outTradeNo" class="clickable"
                    @click="$router.push({ path: '/orders', query: { order: o.outTradeNo } })">
                  <td class="mono nowrap">{{ o.outTradeNo }}</td>
                  <td>{{ o.subject }}</td>
                  <td class="nowrap">{{ CHANNEL_LABEL[o.channel] || o.channel }} · {{ SCENE_LABEL[o.scene] || o.scene }}</td>
                  <td><Badge kind="mode" :value="o.channelMode || 'UNKNOWN'" /></td>
                  <td class="amount">{{ yuan(o.amount) }}</td>
                  <td><Badge kind="status" :value="o.status" /></td>
                  <td class="nowrap" style="font-size:12px">{{ fmtShortTime(o.createdAt) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <div style="display:flex;flex-direction:column;gap:16px">
          <div class="card">
            <div class="card-head">
              <div class="card-title">最近退款</div>
              <button class="btn btn-sm btn-ghost" @click="$router.push('/refunds')">全部</button>
            </div>
            <div class="card-body" style="padding-top:10px;padding-bottom:10px">
              <div v-if="!data.recentRefunds.length" class="empty-state" style="padding:16px">暂无退款记录</div>
              <div v-for="r in data.recentRefunds" :key="r.outRefundNo" style="padding:8px 0;border-bottom:1px solid var(--line-2);font-size:12.5px">
                <div class="flex gap-8 wrap" style="justify-content:space-between">
                  <button class="link-btn mono" @click="$router.push({ path: '/orders', query: { order: r.outTradeNo } })">{{ r.outRefundNo }}</button>
                  <span class="amount">{{ yuan(r.refundAmount) }}</span>
                </div>
                <div class="flex gap-8" style="margin-top:3px">
                  <Badge kind="status" :value="r.status" />
                  <span class="muted">{{ fmtShortTime(r.createdAt) }}</span>
                </div>
              </div>
            </div>
          </div>

          <div class="card">
            <div class="card-head">
              <div class="card-title">最近告警</div>
              <button class="btn btn-sm btn-ghost" @click="$router.push('/events')">全部</button>
            </div>
            <div class="card-body" style="padding-top:6px;padding-bottom:8px">
              <div v-if="!data.alerts.length" class="empty-state" style="padding:16px">暂无告警</div>
              <div v-for="a in data.alerts" :key="a.alertId" class="alert-row">
                <span class="sev" :class="`sev-${a.severity}`">{{ a.severity }}</span>
                <div class="grow">
                  <div><b>{{ a.alertType }}</b></div>
                  <div class="muted" style="font-size:12px">{{ a.summary }}</div>
                  <div class="muted-2" style="font-size:11px">{{ fmtShortTime(a.createdAt) }}</div>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { api } from '../api'
import { CHANNEL_LABEL, MODE_META, SCENE_LABEL, STATUS_LABEL, fmtShortTime, fmtTime, yuan } from '../utils'
import Badge from '../components/Badge.vue'

const data = ref(null)
const loading = ref(false)
const error = ref('')
let timer = null

const funds = computed(() => data.value?.funds || {})
const nonRealChannels = computed(() =>
  (data.value?.channels || []).filter(c => c.mode !== 'REAL'))
const trendEmpty = computed(() =>
  (funds.value.dailyTrend || []).every(p => !p.paidAmount && !p.refundAmount))
const maxTrend = computed(() => {
  const vals = (funds.value.dailyTrend || []).flatMap(p => [p.paidAmount || 0, p.refundAmount || 0])
  return Math.max(1, ...vals)
})
const statusRows = computed(() => {
  const counts = funds.value.statusCounts || {}
  const total = Math.max(1, funds.value.orderCount || 0)
  const colors = { INIT: '#94a3b8', PAYING: '#f59e0b', PAID: '#059669', CLOSED: '#64748b', REFUNDING: '#0ea5e9', REFUNDED: '#7c3aed' }
  return Object.keys(counts).map(status => ({
    status,
    label: STATUS_LABEL[status] || status,
    count: counts[status],
    pct: Math.round((counts[status] / total) * 100),
    color: colors[status] || '#94a3b8'
  }))
})

function barH(cents) {
  const v = Number(cents || 0)
  if (v <= 0) return 0
  return Math.max(3, (v / maxTrend.value) * 140)
}
function barX(i) {
  return (720 / 7) * i + 720 / 7 / 2
}
function modeNoticeClass(mode) {
  if (mode === 'REAL') return 'notice-success'
  if (mode === 'SANDBOX') return 'notice-info'
  return 'notice-purple'
}

async function load(silent = false) {
  if (!silent) loading.value = true
  try {
    data.value = await api('/overview')
    error.value = ''
  } catch (e) {
    if (!silent) error.value = e.message || '加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  load()
  timer = setInterval(() => {
    if (document.visibilityState === 'visible') load(true)
  }, 15000)
})
onUnmounted(() => clearInterval(timer))
</script>
